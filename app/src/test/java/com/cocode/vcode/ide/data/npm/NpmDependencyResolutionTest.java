package com.cocode.vcode.ide.data.npm;

import android.content.Context;

import com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex;
import com.cocode.vcode.ide.core.autocomplete.types.TypeDefinitionIndexer;
import com.cocode.vcode.ide.core.lsp.LspDocumentManager;
import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.model.CompletionItem;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.data.npm.registry.NpmRegistryClient;
import com.cocode.vcode.ide.data.npm.sync.PackageJsonSync;
import com.cocode.vcode.ide.data.npm.sync.PackageLockJsonSync;
import com.cocode.vcode.ide.data.watcher.ProjectFileWatcher;
import com.cocode.vcode.ide.utils.FileUtils;
import com.cocode.vcode.ide.views.CodeEditText;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Tests transitive npm dependency installation, file-watcher coordination,
 * declaration indexing (exports, nested references, and JS fallbacks), and open-buffer manifest sync.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class NpmDependencyResolutionTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File projectRoot;
    private ServerSocket mockRegistrySocket;
    private volatile boolean mockRegistryRunning;
    private CodeEditText activeEditor;

    @Before
    public void setUp() throws Exception {
        projectRoot = tempFolder.newFolder("pipeline12_project");
        ProjectSymbolIndex.getInstance().clearInMemorySymbols();
        TypeDefinitionIndexer.clearIndexedPackages();
        closeAllOpenDocuments();

        Context context = RuntimeEnvironment.getApplication();
        context.setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight);
        DefaultVirtualFileSystem.getInstance().setApplicationContext(context);
    }

    @After
    public void tearDown() {
        NpmRegistryClient.setRegistryBaseUrlForTest(null);
        mockRegistryRunning = false;
        if (mockRegistrySocket != null) {
            try {
                mockRegistrySocket.close();
            } catch (Exception ignored) {
            }
            mockRegistrySocket = null;
        }
        if (activeEditor != null) {
            activeEditor.unregisterActiveEditor();
            activeEditor = null;
        }
        closeAllOpenDocuments();
        ProjectSymbolIndex.getInstance().clearInMemorySymbols();
        TypeDefinitionIndexer.clearIndexedPackages();
    }

    @Test
    public void npmRegistryClient_resolvesSemVerRangesCorrectly() throws Exception {
        assertTrue(NpmRegistryClient.satisfies("1.4.2", "^1.2.0"));
        assertFalse(NpmRegistryClient.satisfies("2.0.0", "^1.2.0"));
        assertTrue(NpmRegistryClient.satisfies("0.2.5", "^0.2.3"));
        assertFalse(NpmRegistryClient.satisfies("0.3.0", "^0.2.3"));
        assertTrue(NpmRegistryClient.satisfies("0.0.3", "^0.0.3"));
        assertFalse(NpmRegistryClient.satisfies("0.0.4", "^0.0.3"));

        assertTrue(NpmRegistryClient.satisfies("1.2.9", "~1.2.3"));
        assertFalse(NpmRegistryClient.satisfies("1.3.0", "~1.2.3"));

        assertTrue(NpmRegistryClient.satisfies("2.1.0", ">=2.0.0"));
        assertFalse(NpmRegistryClient.satisfies("1.9.9", ">=2.0.0"));
        assertTrue(NpmRegistryClient.satisfies("1.5.0", ">=1.0.0 <2.0.0"));
        assertFalse(NpmRegistryClient.satisfies("2.0.0", ">=1.0.0 <2.0.0"));
        assertTrue(NpmRegistryClient.satisfies("1.2.3", "1.2.3"));
        assertFalse(NpmRegistryClient.satisfies("1.2.4", "1.2.3"));
        assertTrue(NpmRegistryClient.satisfies("3.0.0", "^1.0.0 || >=3.0.0"));
        assertFalse(NpmRegistryClient.satisfies("1.5.0-beta.1", "^1.0.0"));

        JSONObject root = new JSONObject("{\n"
                + "  \"dist-tags\": {\"latest\": \"2.0.0\"},\n"
                + "  \"versions\": {\n"
                + "    \"1.2.0\": {\"version\":\"1.2.0\",\"dist\":{\"tarball\":\"http://t/1.2.0.tgz\"}},\n"
                + "    \"1.4.2\": {\"version\":\"1.4.2\",\"dist\":{\"tarball\":\"http://t/1.4.2.tgz\"}},\n"
                + "    \"1.5.0-rc.1\": {\"version\":\"1.5.0-rc.1\",\"dist\":{\"tarball\":\"http://t/1.5.0-rc.1.tgz\"}},\n"
                + "    \"2.0.0\": {\"version\":\"2.0.0\",\"dist\":{\"tarball\":\"http://t/2.0.0.tgz\"}}\n"
                + "  }\n"
                + "}");

        com.cocode.vcode.ide.data.npm.model.NpmPackageInfo caret =
                NpmRegistryClient.resolvePackageMetadata(root, "demo-pkg", "^1.2.0");
        assertEquals("1.4.2", caret.getVersion());

        com.cocode.vcode.ide.data.npm.model.NpmPackageInfo tilde =
                NpmRegistryClient.resolvePackageMetadata(root, "demo-pkg", "~1.2.0");
        assertEquals("1.2.0", tilde.getVersion());
    }

    @Test
    public void installPackageSynchronously_resolvesTransitiveBfsAndPausesGlobalWatcher() throws Exception {
        Map<String, byte[]> tarballs = new HashMap<>();
        tarballs.put("/tarballs/app-core-1.2.0.tgz", buildPackageTgz(
                "{\"name\":\"app-core\",\"version\":\"1.2.0\",\"dependencies\":{\"dep-a\":\"^1.0.0\",\"shared-leaf\":\">=1.0.0 <2.0.0\"}}",
                "export function bootApp() { return 1; }\n"
        ));
        tarballs.put("/tarballs/dep-a-1.3.0.tgz", buildPackageTgz(
                "{\"name\":\"dep-a\",\"version\":\"1.3.0\",\"dependencies\":{\"leaf-tilde\":\"~1.1.0\",\"shared-leaf\":\"^1.0.0\",\"cycle-b\":\"^1.0.0\"}}",
                "export function depHelper() { return 2; }\n"
        ));
        tarballs.put("/tarballs/cycle-b-1.0.4.tgz", buildPackageTgz(
                "{\"name\":\"cycle-b\",\"version\":\"1.0.4\",\"dependencies\":{\"dep-a\":\"^1.0.0\"}}",
                "export function cycleFn() { return 3; }\n"
        ));
        tarballs.put("/tarballs/shared-leaf-1.2.0.tgz", buildPackageTgz(
                "{\"name\":\"shared-leaf\",\"version\":\"1.2.0\"}",
                "export function leafUtil() { return 4; }\n"
        ));
        tarballs.put("/tarballs/leaf-tilde-1.1.5.tgz", buildPackageTgz(
                "{\"name\":\"leaf-tilde\",\"version\":\"1.1.5\"}",
                "export function tildeUtil() { return 5; }\n"
        ));

        Map<String, String> metadataJson = new HashMap<>();
        metadataJson.put("/app-core", "{\n"
                + "  \"name\": \"app-core\",\n"
                + "  \"dist-tags\": {\"latest\": \"2.0.0\"},\n"
                + "  \"versions\": {\n"
                + "    \"1.2.0\": {\"version\":\"1.2.0\",\"dist\":{\"tarball\":\"BASE/tarballs/app-core-1.2.0.tgz\"}},\n"
                + "    \"2.0.0\": {\"version\":\"2.0.0\",\"dist\":{\"tarball\":\"BASE/tarballs/app-core-2.0.0.tgz\"}}\n"
                + "  }\n"
                + "}");
        metadataJson.put("/dep-a", "{\n"
                + "  \"name\": \"dep-a\",\n"
                + "  \"dist-tags\": {\"latest\": \"2.0.0\"},\n"
                + "  \"versions\": {\n"
                + "    \"1.3.0\": {\"version\":\"1.3.0\",\"dist\":{\"tarball\":\"BASE/tarballs/dep-a-1.3.0.tgz\"}},\n"
                + "    \"2.0.0\": {\"version\":\"2.0.0\",\"dist\":{\"tarball\":\"BASE/tarballs/dep-a-2.0.0.tgz\"}}\n"
                + "  }\n"
                + "}");
        metadataJson.put("/cycle-b", "{\n"
                + "  \"name\": \"cycle-b\",\n"
                + "  \"dist-tags\": {\"latest\": \"1.0.4\"},\n"
                + "  \"versions\": {\n"
                + "    \"1.0.4\": {\"version\":\"1.0.4\",\"dist\":{\"tarball\":\"BASE/tarballs/cycle-b-1.0.4.tgz\"}}\n"
                + "  }\n"
                + "}");
        metadataJson.put("/shared-leaf", "{\n"
                + "  \"name\": \"shared-leaf\",\n"
                + "  \"dist-tags\": {\"latest\": \"2.0.0\"},\n"
                + "  \"versions\": {\n"
                + "    \"1.1.5\": {\"version\":\"1.1.5\",\"dist\":{\"tarball\":\"BASE/tarballs/shared-leaf-1.1.5.tgz\"}},\n"
                + "    \"1.2.0\": {\"version\":\"1.2.0\",\"dist\":{\"tarball\":\"BASE/tarballs/shared-leaf-1.2.0.tgz\"}},\n"
                + "    \"2.0.0\": {\"version\":\"2.0.0\",\"dist\":{\"tarball\":\"BASE/tarballs/shared-leaf-2.0.0.tgz\"}}\n"
                + "  }\n"
                + "}");
        metadataJson.put("/leaf-tilde", "{\n"
                + "  \"name\": \"leaf-tilde\",\n"
                + "  \"dist-tags\": {\"latest\": \"2.0.0\"},\n"
                + "  \"versions\": {\n"
                + "    \"1.1.5\": {\"version\":\"1.1.5\",\"dist\":{\"tarball\":\"BASE/tarballs/leaf-tilde-1.1.5.tgz\"}},\n"
                + "    \"1.2.0\": {\"version\":\"1.2.0\",\"dist\":{\"tarball\":\"BASE/tarballs/leaf-tilde-1.2.0.tgz\"}},\n"
                + "    \"2.0.0\": {\"version\":\"2.0.0\",\"dist\":{\"tarball\":\"BASE/tarballs/leaf-tilde-2.0.0.tgz\"}}\n"
                + "  }\n"
                + "}");

        final boolean[] sawWatcherPausedDuringDownload = {false};
        startMockRegistryServer(metadataJson, tarballs, () -> {
            if (ProjectFileWatcher.getInstance().isPaused()) {
                sawWatcherPausedDuringDownload[0] = true;
            }
        });

        ProjectFileWatcher watcher = new ProjectFileWatcher(projectRoot, () -> {
        });
        watcher.startWatching();
        try {
            assertFalse(ProjectFileWatcher.getInstance().isPaused());
            assertFalse(watcher.isPaused());

            String installedVer = PackageManagerService.getInstance()
                    .installPackageSynchronously(projectRoot, "app-core", "^1.0.0", false, null);

            assertEquals("1.2.0", installedVer);
            assertTrue("Global ProjectFileWatcher.getInstance() must be paused during tarball extraction",
                    sawWatcherPausedDuringDownload[0]);
            assertFalse("Global ProjectFileWatcher.getInstance() must resume after install completes",
                    ProjectFileWatcher.getInstance().isPaused());
            assertFalse("Active ProjectFileWatcher must resume after install completes", watcher.isPaused());

            // Verify all direct and transitive dependencies extracted with compatible SemVer versions
            File nm = new File(projectRoot, "node_modules");
            assertTrue(new File(nm, "app-core/index.js").exists());
            assertEquals("1.3.0", readPkgVersion(new File(nm, "dep-a/package.json")));
            assertEquals("1.0.4", readPkgVersion(new File(nm, "cycle-b/package.json")));
            assertEquals("1.2.0", readPkgVersion(new File(nm, "shared-leaf/package.json")));
            assertEquals("1.1.5", readPkgVersion(new File(nm, "leaf-tilde/package.json")));

            // Root package.json contains only the direct dependency
            Map<String, String> rootDeps = PackageJsonSync.getDependencies(projectRoot);
            assertEquals("^1.2.0", rootDeps.get("app-core"));
            assertFalse(rootDeps.containsKey("dep-a"));
            assertFalse(rootDeps.containsKey("cycle-b"));
            assertFalse(rootDeps.containsKey("shared-leaf"));
            assertFalse(rootDeps.containsKey("leaf-tilde"));

            // Lockfile records all direct and transitive packages
            JSONObject lockJson = PackageLockJsonSync.readPackageLockJson(projectRoot);
            assertNotNull(lockJson);
            JSONObject packages = lockJson.getJSONObject("packages");
            assertTrue(packages.has("node_modules/app-core"));
            assertTrue(packages.has("node_modules/dep-a"));
            assertTrue(packages.has("node_modules/cycle-b"));
            assertTrue(packages.has("node_modules/shared-leaf"));
            assertTrue(packages.has("node_modules/leaf-tilde"));
            assertFalse(packages.getJSONObject("").getJSONObject("dependencies").has("dep-a"));

            // Failure path still resumes watcher via try-finally
            try {
                PackageManagerService.getInstance()
                        .installPackageSynchronously(projectRoot, "missing-pkg", "1.0.0", false, null);
                fail("Expected exception for missing package");
            } catch (Exception expected) {
                // expected
            }
            assertFalse(ProjectFileWatcher.getInstance().isPaused());
            assertFalse(watcher.isPaused());
        } finally {
            watcher.stopWatching();
        }
    }

    @Test
    public void typeDefinitionIndexer_supportsExportsSubpathsDepth4AndJsFallback() throws Exception {
        File nodeModules = new File(projectRoot, "node_modules");

        // 1. Package using "exports" -> "." -> "import" -> "types" and subpath "types"
        File exportsPkg = new File(nodeModules, "modern-exports");
        new File(exportsPkg, "esm").mkdirs();
        FileUtils.writeFile(new File(exportsPkg, "package.json"), "{\n"
                + "  \"name\": \"modern-exports\",\n"
                + "  \"exports\": {\n"
                + "    \".\": { \"import\": { \"types\": \"./esm/entry.d.mts\", \"default\": \"./esm/entry.mjs\" } },\n"
                + "    \"./client\": { \"types\": \"./esm/client.d.ts\" }\n"
                + "  }\n"
                + "}");
        FileUtils.writeFile(new File(exportsPkg, "esm/entry.d.mts"),
                "export function createModernClient(url: string): void;\n");
        FileUtils.writeFile(new File(exportsPkg, "esm/client.d.ts"),
                "export function subpathClientHelper(): string;\n");

        assertTrue(TypeDefinitionIndexer.indexPackage(projectRoot, "modern-exports"));
        assertTrue(hasSymbol(ProjectSymbolIndex.getInstance().getExportsForPath("modern-exports"), "createModernClient"));
        assertTrue(hasSymbol(ProjectSymbolIndex.getInstance().getExportsForPath("modern-exports"), "subpathClientHelper"));

        // 2. Recursive /// <reference path /> and export * from './...' up to depth 4 (excluding depth 5)
        File deepPkg = new File(nodeModules, "deep-types");
        new File(deepPkg, "sub").mkdirs();
        FileUtils.writeFile(new File(deepPkg, "package.json"),
                "{\"name\":\"deep-types\",\"typings\":\"./index.d.ts\"}");
        FileUtils.writeFile(new File(deepPkg, "index.d.ts"),
                "/// <reference path=\"./d1.d.ts\" />\nexport function depth0Fn(): void;\n");
        FileUtils.writeFile(new File(deepPkg, "d1.d.ts"),
                "export * from './d2';\nexport function depth1Fn(): void;\n");
        FileUtils.writeFile(new File(deepPkg, "d2.d.ts"),
                "export * from './sub/d3.js';\nexport function depth2Fn(): void;\n");
        FileUtils.writeFile(new File(deepPkg, "sub/d3.d.ts"),
                "export * from './d4'\nexport function depth3Fn(): void;\n");
        FileUtils.writeFile(new File(deepPkg, "sub/d4.d.ts"),
                "export * from './d5';\nexport function depth4Fn(): void;\n");
        FileUtils.writeFile(new File(deepPkg, "sub/d5.d.ts"),
                "export function depth5ExcludedFn(): void;\n");

        assertTrue(TypeDefinitionIndexer.indexPackage(projectRoot, "deep-types"));
        List<CompletionItem> deepExports = ProjectSymbolIndex.getInstance().getExportsForPath("deep-types");
        assertTrue(hasSymbol(deepExports, "depth0Fn"));
        assertTrue(hasSymbol(deepExports, "depth1Fn"));
        assertTrue(hasSymbol(deepExports, "depth2Fn"));
        assertTrue(hasSymbol(deepExports, "depth3Fn"));
        assertTrue(hasSymbol(deepExports, "depth4Fn"));
        assertFalse("Depth 5 declarations beyond recursion cap 4 must not be indexed",
                hasSymbol(deepExports, "depth5ExcludedFn"));

        // 3. Package without .d.ts falling back to main .mjs exports via SymbolExtractor
        File untypedPkg = new File(nodeModules, "untyped-esm");
        new File(untypedPkg, "dist").mkdirs();
        FileUtils.writeFile(new File(untypedPkg, "package.json"), "{\n"
                + "  \"name\": \"untyped-esm\",\n"
                + "  \"exports\": { \".\": { \"import\": \"./dist/entry.mjs\" } }\n"
                + "}");
        FileUtils.writeFile(new File(untypedPkg, "dist/entry.mjs"),
                "export function fetchData(url, options) { return url; }\n"
                        + "export class DataClient {\n"
                        + "  constructor(endpoint) {}\n"
                        + "}\n"
                        + "function unexportedInternalHelper() { return 0; }\n");

        assertTrue(TypeDefinitionIndexer.indexPackage(projectRoot, "untyped-esm"));
        List<CompletionItem> jsExports = ProjectSymbolIndex.getInstance().getExportsForPath("untyped-esm");
        assertTrue(hasSymbol(jsExports, "fetchData"));
        assertTrue(hasSymbol(jsExports, "DataClient"));
        assertFalse("Unexported helper must not appear in package exports",
                hasSymbol(jsExports, "unexportedInternalHelper"));
    }

    @Test
    public void packageJsonAndLockSync_updatesOpenDocumentStoreSnapshotAndLiveCodeEditTextWithCursorStability() throws Exception {
        File pkgJsonFile = new File(projectRoot, "package.json");
        File lockJsonFile = new File(projectRoot, "package-lock.json");

        String initialPkg = "{\n"
                + "  \"name\": \"sync-app\",\n"
                + "  \"version\": \"1.0.0\",\n"
                + "  \"dependencies\": {\n"
                + "    \"alpha\": \"1.0.0\"\n"
                + "  }\n"
                + "}";
        String initialLock = "{\n"
                + "  \"name\": \"sync-app\",\n"
                + "  \"version\": \"1.0.0\",\n"
                + "  \"lockfileVersion\": 3,\n"
                + "  \"requires\": true,\n"
                + "  \"packages\": {}\n"
                + "}";

        FileUtils.writeFile(pkgJsonFile, initialPkg);
        FileUtils.writeFile(lockJsonFile, initialLock);

        String pkgKey = UriNormalizer.normalize(pkgJsonFile.getAbsolutePath());
        String lockKey = UriNormalizer.normalize(lockJsonFile.getAbsolutePath());

        DocumentStore store = DocumentStore.getInstance();
        store.openDocument(pkgKey, "json", 1, initialPkg);
        LspDocumentManager.getInstance().openDocument(lockKey, initialLock, "json", 1);

        activeEditor = new CodeEditText(RuntimeEnvironment.getApplication());
        activeEditor.setCurrentFile(pkgJsonFile);
        activeEditor.setText(initialPkg);
        pumpEditorUi();

        // Place cursor at line 1, column 4 (inside `"name": "sync-app"`) and keep its flat offset
        int targetCursorOffset = initialPkg.indexOf("\"name\"") + 2;
        activeEditor.setSelection(targetCursorOffset);
        pumpEditorUi();
        assertEquals(targetCursorOffset, activeEditor.getSelectionStart());

        // Trigger atomic write + buffer sync via PackageJsonSync & PackageLockJsonSync
        PackageJsonSync.addDependency(projectRoot, "zod", "3.23.8", false);
        PackageLockJsonSync.recordPackage(
                projectRoot,
                "zod",
                "3.23.8",
                "https://registry.npmjs.org/zod/-/zod-3.23.8.tgz",
                "sha512-zod-hash",
                "MIT",
                false
        );
        pumpEditorUi();

        TextSnapshot pkgSnapshot = store.getSnapshot(pkgKey);
        assertNotNull(pkgSnapshot);
        assertTrue("DocumentStore snapshot for package.json must reflect newly added dependency",
                pkgSnapshot.getText().toString().contains("\"zod\""));
        assertTrue("DocumentStore version should increment", pkgSnapshot.getVersion() > 1);

        TextSnapshot lockSnapshot = store.getSnapshot(lockKey);
        assertNotNull(lockSnapshot);
        JSONObject lockSnapshotJson = new JSONObject(lockSnapshot.getText().toString());
        assertTrue("DocumentStore snapshot for package-lock.json must reflect newly recorded package",
                lockSnapshotJson.getJSONObject("packages").has("node_modules/zod"));

        assertTrue("Live CodeEditText tab must refresh to updated package.json",
                activeEditor.getTextAsString().contains("\"zod\""));
        assertEquals("Cursor offset on earlier manifest line must remain stable across buffer refresh",
                targetCursorOffset, activeEditor.getSelectionStart());
    }

    private void startMockRegistryServer(Map<String, String> metadataByPath,
                                         Map<String, byte[]> tarballsByPath,
                                         Runnable onRequest) throws Exception {
        mockRegistrySocket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        mockRegistryRunning = true;
        int port = mockRegistrySocket.getLocalPort();
        String baseUrl = "http://127.0.0.1:" + port;

        Thread serverThread = new Thread(() -> {
            while (mockRegistryRunning && mockRegistrySocket != null && !mockRegistrySocket.isClosed()) {
                try (Socket client = mockRegistrySocket.accept()) {
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                    String requestLine = reader.readLine();
                    if (requestLine == null) {
                        continue;
                    }
                    // Consume HTTP request headers until blank line
                    String headerLine;
                    while ((headerLine = reader.readLine()) != null && !headerLine.isEmpty()) {
                        // skip
                    }
                    if (onRequest != null) {
                        onRequest.run();
                    }
                    String[] parts = requestLine.split(" ");
                    String path = parts.length >= 2 ? parts[1] : "/";
                    int qIdx = path.indexOf('?');
                    if (qIdx >= 0) {
                        path = path.substring(0, qIdx);
                    }

                    int statusCode = 404;
                    String statusText = "Not Found";
                    String contentType = "application/json";
                    byte[] body = "{\"error\":\"Not found\"}".getBytes(StandardCharsets.UTF_8);

                    if (tarballsByPath.containsKey(path)) {
                        statusCode = 200;
                        statusText = "OK";
                        contentType = "application/octet-stream";
                        body = tarballsByPath.get(path);
                    } else if (metadataByPath.containsKey(path)) {
                        statusCode = 200;
                        statusText = "OK";
                        String json = metadataByPath.get(path).replace("BASE", baseUrl);
                        body = json.getBytes(StandardCharsets.UTF_8);
                    }

                    String headers = "HTTP/1.1 " + statusCode + " " + statusText + "\r\n"
                            + "Content-Type: " + contentType + "\r\n"
                            + "Content-Length: " + body.length + "\r\n"
                            + "Connection: close\r\n\r\n";
                    OutputStream os = client.getOutputStream();
                    os.write(headers.getBytes(StandardCharsets.US_ASCII));
                    os.write(body);
                    os.flush();
                } catch (Exception ignored) {
                    if (!mockRegistryRunning) {
                        break;
                    }
                }
            }
        }, "NpmMockRegistry");
        serverThread.setDaemon(true);
        serverThread.start();
        NpmRegistryClient.setRegistryBaseUrlForTest(baseUrl);
    }

    private static byte[] buildPackageTgz(String packageJsonContent, String indexJsContent) throws Exception {
        ByteArrayOutputStream tarBytes = new ByteArrayOutputStream();
        writeTarEntry(tarBytes, "package/package.json", packageJsonContent.getBytes(StandardCharsets.UTF_8));
        writeTarEntry(tarBytes, "package/index.js", indexJsContent.getBytes(StandardCharsets.UTF_8));
        tarBytes.write(new byte[1024]);

        ByteArrayOutputStream gzipped = new ByteArrayOutputStream();
        try (GZIPOutputStream gzipOut = new GZIPOutputStream(gzipped)) {
            gzipOut.write(tarBytes.toByteArray());
        }
        return gzipped.toByteArray();
    }

    private static void writeTarEntry(ByteArrayOutputStream tarOut, String name, byte[] data) throws Exception {
        byte[] header = new byte[512];
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(nameBytes, 0, header, 0, Math.min(nameBytes.length, 100));
        System.arraycopy("0000644\0".getBytes(StandardCharsets.US_ASCII), 0, header, 100, 8);
        System.arraycopy("0000000\0".getBytes(StandardCharsets.US_ASCII), 0, header, 108, 8);
        System.arraycopy("0000000\0".getBytes(StandardCharsets.US_ASCII), 0, header, 116, 8);
        String sizeOctal = String.format(Locale.US, "%011o ", data.length);
        System.arraycopy(sizeOctal.getBytes(StandardCharsets.US_ASCII), 0, header, 124, 12);
        System.arraycopy("00000000000 ".getBytes(StandardCharsets.US_ASCII), 0, header, 136, 12);
        for (int i = 148; i < 156; i++) {
            header[i] = ' ';
        }
        header[156] = '0';
        System.arraycopy("ustar\0".getBytes(StandardCharsets.US_ASCII), 0, header, 257, 6);
        System.arraycopy("00".getBytes(StandardCharsets.US_ASCII), 0, header, 263, 2);

        long chk = 0;
        for (byte b : header) {
            chk += (b & 0xFF);
        }
        String chkOctal = String.format(Locale.US, "%06o\0 ", chk);
        System.arraycopy(chkOctal.getBytes(StandardCharsets.US_ASCII), 0, header, 148, 8);

        tarOut.write(header);
        tarOut.write(data);
        int pad = 512 - (data.length % 512);
        if (pad < 512) {
            tarOut.write(new byte[pad]);
        }
    }

    private static String readPkgVersion(File pkgJsonFile) throws Exception {
        assertTrue("Expected extracted manifest: " + pkgJsonFile, pkgJsonFile.exists());
        return new JSONObject(FileUtils.readFile(pkgJsonFile)).getString("version");
    }

    private static boolean hasSymbol(List<CompletionItem> items, String label) {
        if (items == null) return false;
        for (CompletionItem item : items) {
            if (label.equals(item.getLabel())) {
                return true;
            }
        }
        return false;
    }

    private void pumpEditorUi() {
        for (int i = 0; i < 40; i++) {
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
            if (activeEditor != null && !activeEditor.isSettingText()) {
                break;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException ignored) {
            }
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
    }

    private static void closeAllOpenDocuments() {
        DocumentStore store = DocumentStore.getInstance();
        for (String path : store.getOpenDocumentPaths()) {
            store.closeDocument(path);
        }
    }
}

