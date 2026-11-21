package com.cocode.vcode.ide.data.npm;

import android.content.Context;

import com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex;
import com.cocode.vcode.ide.core.autocomplete.types.TypeDefinitionIndexer;
import com.cocode.vcode.ide.core.lsp.LspDocumentManager;
import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.lsp.resolution.PackageManifestCache;
import com.cocode.vcode.ide.core.model.CompletionItem;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.data.npm.extractor.NpmTarballExtractor;
import com.cocode.vcode.ide.data.npm.model.NpmPackageInfo;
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
    private String mockRegistryBaseUrl;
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
        mockRegistryBaseUrl = baseUrl;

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

    @Test
    public void npmTarballExtractor_createsStagingFolderAndMarkerAndCleansUpOnFailure() throws Exception {
        Map<String, byte[]> tarballs = new HashMap<>();
        tarballs.put("/tarballs/good-pkg-1.0.0.tgz", buildPackageTgz(
                "{\"name\":\"good-pkg\",\"version\":\"1.0.0\",\"main\":\"index.js\"}",
                "module.exports = 'good';\n"
        ));
        // Corrupted tarball: incomplete gzipped stream
        tarballs.put("/tarballs/corrupt-pkg-1.0.0.tgz", new byte[]{0x1f, (byte) 0x8b, 0x08, 0x00, 0x01, 0x02});

        Map<String, String> metadata = new HashMap<>();
        startMockRegistryServer(metadata, tarballs, null);

        File nodeModules = new File(projectRoot, "node_modules");
        nodeModules.mkdirs();

        // 1. Successful extraction
        File goodDest = new File(nodeModules, "good-pkg");
        String goodUrl = mockRegistryBaseUrl + "/tarballs/good-pkg-1.0.0.tgz";
        int extracted = NpmTarballExtractor.extractFromUrl(goodUrl, goodDest, null);
        assertTrue(extracted > 0);
        assertTrue("Destination directory must exist after clean extraction", goodDest.exists());
        assertTrue(".vcode_complete marker must be present",
                new File(goodDest, NpmTarballExtractor.COMPLETION_MARKER).exists());
        assertTrue("package.json must be present", new File(goodDest, "package.json").exists());
        assertTrue("index.js must be present", new File(goodDest, "index.js").exists());

        File stagingGood = NpmTarballExtractor.getStagingDirectory(goodDest);
        assertFalse("Staging directory must not remain after successful atomic move", stagingGood.exists());

        // 2. Corrupt extraction failure
        File corruptDest = new File(nodeModules, "corrupt-pkg");
        String corruptUrl = mockRegistryBaseUrl + "/tarballs/corrupt-pkg-1.0.0.tgz";
        try {
            NpmTarballExtractor.extractFromUrl(corruptUrl, corruptDest, null);
            fail("Expected IOException on corrupted tarball stream");
        } catch (Exception expected) {
            // expected
        }

        assertFalse("Destination directory must NOT be created on corrupt stream", corruptDest.exists());
        File stagingCorrupt = NpmTarballExtractor.getStagingDirectory(corruptDest);
        assertFalse("Staging directory must be cleaned up on failure", stagingCorrupt.exists());
    }

    @Test
    public void isPackageSatisfiedOnDisk_requiresCompletionMarkerOrValidMainEntry() throws Exception {
        File nodeModules = new File(projectRoot, "node_modules");
        File partialDir = new File(nodeModules, "partial-pkg");
        partialDir.mkdirs();
        File partialPkgJson = new File(partialDir, "package.json");
        FileUtils.writeFile(partialPkgJson, "{\"name\":\"partial-pkg\",\"version\":\"1.0.0\",\"main\":\"dist/bundle.js\"}");

        // Without completion marker or dist/bundle.js entry file, partial extraction is invalid
        assertFalse(PackageManagerService.isPackageSatisfiedOnDisk(partialPkgJson, "^1.0.0"));

        // Adding completion marker validates package
        File marker = new File(partialDir, NpmTarballExtractor.COMPLETION_MARKER);
        FileUtils.writeFile(marker, "complete");
        assertTrue(PackageManagerService.isPackageSatisfiedOnDisk(partialPkgJson, "^1.0.0"));

        // Legacy / manual package without marker but with valid main entry file is satisfied
        File legacyDir = new File(nodeModules, "legacy-pkg");
        legacyDir.mkdirs();
        File legacyPkgJson = new File(legacyDir, "package.json");
        FileUtils.writeFile(legacyPkgJson, "{\"name\":\"legacy-pkg\",\"version\":\"2.5.0\",\"main\":\"lib/main.js\"}");
        File libDir = new File(legacyDir, "lib");
        libDir.mkdirs();
        FileUtils.writeFile(new File(libDir, "main.js"), "module.exports = {};");
        assertTrue(PackageManagerService.isPackageSatisfiedOnDisk(legacyPkgJson, "^2.0.0"));
    }

    @Test
    public void uninstallPackageSynchronously_prunesOrphanedTransitiveDependencies() throws Exception {
        File nodeModules = new File(projectRoot, "node_modules");
        nodeModules.mkdirs();

        // Direct package A depends on child-a and shared-dep
        // Direct package B depends on child-b and shared-dep
        File pkgJsonFile = new File(projectRoot, "package.json");
        FileUtils.writeFile(pkgJsonFile, "{\n"
                + "  \"name\": \"test-app\",\n"
                + "  \"dependencies\": {\n"
                + "    \"parent-a\": \"^1.0.0\",\n"
                + "    \"parent-b\": \"^1.0.0\"\n"
                + "  }\n"
                + "}");

        File lockJsonFile = new File(projectRoot, "package-lock.json");
        FileUtils.writeFile(lockJsonFile, "{\n"
                + "  \"name\": \"test-app\",\n"
                + "  \"version\": \"1.0.0\",\n"
                + "  \"lockfileVersion\": 3,\n"
                + "  \"packages\": {\n"
                + "    \"\": {\n"
                + "      \"dependencies\": {\n"
                + "        \"parent-a\": \"^1.0.0\",\n"
                + "        \"parent-b\": \"^1.0.0\"\n"
                + "      }\n"
                + "    },\n"
                + "    \"node_modules/parent-a\": {\n"
                + "      \"version\": \"1.0.0\",\n"
                + "      \"dependencies\": {\"child-a\": \"^1.0.0\", \"shared-dep\": \"^1.0.0\"}\n"
                + "    },\n"
                + "    \"node_modules/parent-b\": {\n"
                + "      \"version\": \"1.0.0\",\n"
                + "      \"dependencies\": {\"child-b\": \"^1.0.0\", \"shared-dep\": \"^1.0.0\"}\n"
                + "    },\n"
                + "    \"node_modules/child-a\": {\"version\": \"1.0.0\"},\n"
                + "    \"node_modules/child-b\": {\"version\": \"1.0.0\"},\n"
                + "    \"node_modules/shared-dep\": {\"version\": \"1.0.0\"}\n"
                + "  }\n"
                + "}");

        // Create folders on disk
        new File(nodeModules, "parent-a").mkdirs();
        new File(nodeModules, "parent-b").mkdirs();
        new File(nodeModules, "child-a").mkdirs();
        new File(nodeModules, "child-b").mkdirs();
        new File(nodeModules, "shared-dep").mkdirs();

        // 1. Uninstall parent-a
        PackageManagerService.getInstance().uninstallPackageSynchronously(projectRoot, "parent-a");

        // parent-a and child-a should be deleted
        assertFalse(new File(nodeModules, "parent-a").exists());
        assertFalse(new File(nodeModules, "child-a").exists());

        // shared-dep must NOT be deleted because parent-b still reaches it
        assertTrue(new File(nodeModules, "shared-dep").exists());
        assertTrue(new File(nodeModules, "parent-b").exists());
        assertTrue(new File(nodeModules, "child-b").exists());

        JSONObject lock1 = PackageLockJsonSync.readPackageLockJson(projectRoot);
        assertNotNull(lock1);
        JSONObject pkgs1 = lock1.getJSONObject("packages");
        assertFalse(pkgs1.has("node_modules/parent-a"));
        assertFalse(pkgs1.has("node_modules/child-a"));
        assertTrue(pkgs1.has("node_modules/parent-b"));
        assertTrue(pkgs1.has("node_modules/shared-dep"));

        // 2. Uninstall parent-b
        PackageManagerService.getInstance().uninstallPackageSynchronously(projectRoot, "parent-b");

        // All remaining packages should now be deleted
        assertFalse(new File(nodeModules, "parent-b").exists());
        assertFalse(new File(nodeModules, "child-b").exists());
        assertFalse(new File(nodeModules, "shared-dep").exists());

        JSONObject lock2 = PackageLockJsonSync.readPackageLockJson(projectRoot);
        assertNotNull(lock2);
        JSONObject pkgs2 = lock2.getJSONObject("packages");
        assertFalse(pkgs2.has("node_modules/parent-b"));
        assertFalse(pkgs2.has("node_modules/child-b"));
        assertFalse(pkgs2.has("node_modules/shared-dep"));
    }

    @Test
    public void uninstallPackagesBatch_prunesOrphanedDependenciesCleanly() throws Exception {
        File nodeModules = new File(projectRoot, "node_modules");
        nodeModules.mkdirs();

        File pkgJsonFile = new File(projectRoot, "package.json");
        FileUtils.writeFile(pkgJsonFile, "{\n"
                + "  \"name\": \"batch-test\",\n"
                + "  \"dependencies\": {\n"
                + "    \"pkg-x\": \"^1.0.0\",\n"
                + "    \"pkg-y\": \"^1.0.0\"\n"
                + "  }\n"
                + "}");

        File lockJsonFile = new File(projectRoot, "package-lock.json");
        FileUtils.writeFile(lockJsonFile, "{\n"
                + "  \"name\": \"batch-test\",\n"
                + "  \"version\": \"1.0.0\",\n"
                + "  \"lockfileVersion\": 3,\n"
                + "  \"packages\": {\n"
                + "    \"\": {\n"
                + "      \"dependencies\": {\"pkg-x\": \"^1.0.0\", \"pkg-y\": \"^1.0.0\"}\n"
                + "    },\n"
                + "    \"node_modules/pkg-x\": {\"version\": \"1.0.0\", \"dependencies\": {\"sub-x\": \"^1.0.0\"}},\n"
                + "    \"node_modules/pkg-y\": {\"version\": \"1.0.0\", \"dependencies\": {\"sub-y\": \"^1.0.0\"}},\n"
                + "    \"node_modules/sub-x\": {\"version\": \"1.0.0\"},\n"
                + "    \"node_modules/sub-y\": {\"version\": \"1.0.0\"}\n"
                + "  }\n"
                + "}");

        new File(nodeModules, "pkg-x").mkdirs();
        new File(nodeModules, "pkg-y").mkdirs();
        new File(nodeModules, "sub-x").mkdirs();
        new File(nodeModules, "sub-y").mkdirs();

        java.util.List<NpmPackageInfo> toUninstall = new java.util.ArrayList<>();
        toUninstall.add(new NpmPackageInfo("pkg-x", "1.0.0"));
        toUninstall.add(new NpmPackageInfo("pkg-y", "1.0.0"));

        final boolean[] completed = {false};
        PackageManagerService.getInstance().uninstallPackagesBatch(projectRoot, toUninstall,
                new PackageManagerService.BatchOperationCallback() {
                    @Override
                    public void onProgress(int current, int total, String currentPackage, String message, int percent) {
                    }

                    @Override
                    public void onComplete(int successCount, int failCount, java.util.List<String> errors) {
                        completed[0] = true;
                    }
                });

        pumpEditorUi();

        // Both direct and transitive dependencies must be pruned
        assertFalse(new File(nodeModules, "pkg-x").exists());
        assertFalse(new File(nodeModules, "pkg-y").exists());
        assertFalse(new File(nodeModules, "sub-x").exists());
        assertFalse(new File(nodeModules, "sub-y").exists());

        JSONObject lock = PackageLockJsonSync.readPackageLockJson(projectRoot);
        assertNotNull(lock);
        JSONObject pkgs = lock.getJSONObject("packages");
        assertFalse(pkgs.has("node_modules/pkg-x"));
        assertFalse(pkgs.has("node_modules/pkg-y"));
        assertFalse(pkgs.has("node_modules/sub-x"));
        assertFalse(pkgs.has("node_modules/sub-y"));
    }

    @Test
    public void npmTarballExtractor_upgradeOverExistingDirectory_preservesSafetyAndLeavesZeroLeftovers() throws Exception {
        Map<String, byte[]> tarballs = new HashMap<>();
        tarballs.put("/tarballs/upgraded-pkg-2.0.0.tgz", buildPackageTgz(
                "{\"name\":\"upgraded-pkg\",\"version\":\"2.0.0\",\"main\":\"index.js\"}",
                "module.exports = 'v2';\n"
        ));
        tarballs.put("/tarballs/scoped-pkg-1.0.0.tgz", buildPackageTgz(
                "{\"name\":\"@scoped/pkg\",\"version\":\"1.0.0\",\"main\":\"index.js\"}",
                "module.exports = 'scoped';\n"
        ));

        Map<String, String> metadata = new HashMap<>();
        startMockRegistryServer(metadata, tarballs, null);

        File nodeModules = new File(projectRoot, "node_modules");
        nodeModules.mkdirs();

        // 1. Pre-populate existing package directory (v1.0.0) with an obsolete file
        File pkgDir = new File(nodeModules, "upgraded-pkg");
        pkgDir.mkdirs();
        FileUtils.writeFile(new File(pkgDir, "package.json"), "{\"name\":\"upgraded-pkg\",\"version\":\"1.0.0\"}");
        FileUtils.writeFile(new File(pkgDir, "obsolete.txt"), "old content");

        // 2. Extract upgraded version 2.0.0 over non-empty directory
        String upgradeUrl = mockRegistryBaseUrl + "/tarballs/upgraded-pkg-2.0.0.tgz";
        int extracted = NpmTarballExtractor.extractFromUrl(upgradeUrl, pkgDir, null);
        assertTrue(extracted > 0);
        assertTrue(pkgDir.exists());
        assertTrue(new File(pkgDir, NpmTarballExtractor.COMPLETION_MARKER).exists());
        assertEquals("2.0.0", readPkgVersion(new File(pkgDir, "package.json")));
        assertFalse("Obsolete file from previous version must be gone after atomic swap",
                new File(pkgDir, "obsolete.txt").exists());

        // Verify zero staging or backup leftovers remain
        File[] leftovers = nodeModules.listFiles((dir, name) ->
                name.startsWith(NpmTarballExtractor.STAGING_PREFIX) || name.startsWith(NpmTarballExtractor.BACKUP_PREFIX));
        assertTrue("No staging or backup directories may remain after upgrade",
                leftovers == null || leftovers.length == 0);

        // 3. Test scoped package extraction (@scoped/pkg)
        File scopedPkgDir = new File(nodeModules, "@scoped/pkg");
        String scopedUrl = mockRegistryBaseUrl + "/tarballs/scoped-pkg-1.0.0.tgz";
        int scopedExtracted = NpmTarballExtractor.extractFromUrl(scopedUrl, scopedPkgDir, null);
        assertTrue(scopedExtracted > 0);
        assertTrue(scopedPkgDir.exists());
        assertTrue(new File(scopedPkgDir, NpmTarballExtractor.COMPLETION_MARKER).exists());
        assertEquals("1.0.0", readPkgVersion(new File(scopedPkgDir, "package.json")));

        File[] scopedLeftovers = nodeModules.listFiles((dir, name) ->
                name.startsWith(NpmTarballExtractor.STAGING_PREFIX) || name.startsWith(NpmTarballExtractor.BACKUP_PREFIX));
        assertTrue("No staging or backup directories may remain after scoped extraction",
                scopedLeftovers == null || scopedLeftovers.length == 0);
    }

    @Test
    public void npmTarballExtractor_blocksZipSlipDirectoryTraversal() throws Exception {
        ByteArrayOutputStream tarBytes = new ByteArrayOutputStream();
        writeTarEntry(tarBytes, "package/../../evil.js", "evil payload".getBytes(StandardCharsets.UTF_8));
        tarBytes.write(new byte[1024]);

        ByteArrayOutputStream gzipped = new ByteArrayOutputStream();
        try (GZIPOutputStream gzipOut = new GZIPOutputStream(gzipped)) {
            gzipOut.write(tarBytes.toByteArray());
        }

        File destDir = new File(projectRoot, "node_modules/target-pkg");
        destDir.mkdirs();

        try {
            NpmTarballExtractor.extractTgzStream(new java.io.ByteArrayInputStream(gzipped.toByteArray()), destDir);
            fail("Expected SecurityException on Zip Slip path traversal entry");
        } catch (SecurityException expected) {
            assertTrue("Exception message must describe traversal violation",
                    expected.getMessage().contains("Zip Slip") || expected.getMessage().contains("traversal"));
        }

        File escapedFile = new File(projectRoot, "evil.js");
        assertFalse("Escaped file must never be written outside destination directory", escapedFile.exists());
    }

    @Test
    public void uninstallPackage_preservesSharedTransitiveDependencyAndDotfiles() throws Exception {
        File nodeModules = new File(projectRoot, "node_modules");
        nodeModules.mkdirs();

        // Write root package.json with two direct dependencies
        FileUtils.writeFile(new File(projectRoot, "package.json"), "{\n"
                + "  \"name\": \"test-shared-deps\",\n"
                + "  \"version\": \"1.0.0\",\n"
                + "  \"dependencies\": {\n"
                + "    \"app-a\": \"^1.0.0\",\n"
                + "    \"app-b\": \"^1.0.0\"\n"
                + "  }\n"
                + "}");

        // Setup lockfile where both app-a and app-b depend on shared-lib
        FileUtils.writeFile(new File(projectRoot, "package-lock.json"), "{\n"
                + "  \"name\": \"test-shared-deps\",\n"
                + "  \"version\": \"1.0.0\",\n"
                + "  \"lockfileVersion\": 3,\n"
                + "  \"requires\": true,\n"
                + "  \"packages\": {\n"
                + "    \"\": {\n"
                + "      \"name\": \"test-shared-deps\",\n"
                + "      \"version\": \"1.0.0\",\n"
                + "      \"dependencies\": {\n"
                + "        \"app-a\": \"^1.0.0\",\n"
                + "        \"app-b\": \"^1.0.0\"\n"
                + "      }\n"
                + "    },\n"
                + "    \"node_modules/app-a\": {\n"
                + "      \"version\": \"1.0.0\",\n"
                + "      \"dependencies\": {\n"
                + "        \"shared-lib\": \"^1.0.0\"\n"
                + "      }\n"
                + "    },\n"
                + "    \"node_modules/app-b\": {\n"
                + "      \"version\": \"1.0.0\",\n"
                + "      \"dependencies\": {\n"
                + "        \"shared-lib\": \"^1.0.0\"\n"
                + "      }\n"
                + "    },\n"
                + "    \"node_modules/shared-lib\": {\n"
                + "      \"version\": \"1.0.0\"\n"
                + "    }\n"
                + "  }\n"
                + "}");

        // Create directories and .nomedia shield
        File appADir = new File(nodeModules, "app-a");
        appADir.mkdirs();
        File appBDir = new File(nodeModules, "app-b");
        appBDir.mkdirs();
        File sharedLibDir = new File(nodeModules, "shared-lib");
        sharedLibDir.mkdirs();
        File nomediaFile = new File(nodeModules, ".nomedia");
        FileUtils.writeFile(nomediaFile, "");

        // 1. Uninstall app-a: shared-lib must remain intact because app-b still requires it
        PackageManagerService.getInstance().uninstallPackageSynchronously(projectRoot, "app-a");

        Map<String, String> depsAfterA = PackageJsonSync.getDependencies(projectRoot);
        assertFalse("app-a must be removed from package.json", depsAfterA.containsKey("app-a"));
        assertTrue("app-b must remain in package.json", depsAfterA.containsKey("app-b"));

        assertFalse("node_modules/app-a must be deleted", appADir.exists());
        assertTrue("node_modules/shared-lib MUST be preserved because app-b depends on it", sharedLibDir.exists());
        assertTrue(".nomedia shield must be preserved in node_modules", nomediaFile.exists());

        JSONObject lockAfterA = PackageLockJsonSync.readPackageLockJson(projectRoot);
        assertNotNull(lockAfterA);
        JSONObject pkgsAfterA = lockAfterA.getJSONObject("packages");
        assertFalse(pkgsAfterA.has("node_modules/app-a"));
        assertTrue("shared-lib must remain in lockfile while still reachable", pkgsAfterA.has("node_modules/shared-lib"));

        // 2. Uninstall app-b: now shared-lib is an orphan and must be pruned
        PackageManagerService.getInstance().uninstallPackageSynchronously(projectRoot, "app-b");

        Map<String, String> depsAfterB = PackageJsonSync.getDependencies(projectRoot);
        assertFalse(depsAfterB.containsKey("app-b"));
        assertFalse("node_modules/app-b must be deleted", appBDir.exists());
        assertFalse("node_modules/shared-lib must be pruned now that no direct dependency needs it", sharedLibDir.exists());
        assertTrue(".nomedia shield must remain protected even after pruning all dependencies", nomediaFile.exists());

        JSONObject lockAfterB = PackageLockJsonSync.readPackageLockJson(projectRoot);
        assertNotNull(lockAfterB);
        JSONObject pkgsAfterB = lockAfterB.getJSONObject("packages");
        assertFalse(pkgsAfterB.has("node_modules/app-b"));
        assertFalse("shared-lib must be pruned from lockfile", pkgsAfterB.has("node_modules/shared-lib"));
    }

    @Test
    public void packageManifestCache_generationIncrementsOnMutations() throws Exception {
        PackageManifestCache cache = PackageManifestCache.getInstance();
        long g0 = cache.getGeneration();

        cache.invalidateProject(projectRoot);
        long g1 = cache.getGeneration();
        assertTrue("Cache generation must increment on invalidateProject", g1 > g0);

        PackageManagerService.getInstance().pruneOrphanedDependencies(projectRoot);
        long g2 = cache.getGeneration();
        assertTrue("Cache generation must increment on pruneOrphanedDependencies", g2 > g1);
    }

    @Test
    public void npmRegistryClient_sendsAbbreviatedPackumentHeaderAndHandles406Retry() throws Exception {
        final String[] receivedAcceptHeader = new String[1];
        final int[] requestCount = new int[1];

        ServerSocket testServer = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        int port = testServer.getLocalPort();
        String testBaseUrl = "http://127.0.0.1:" + port;

        Thread sThread = new Thread(() -> {
            while (!testServer.isClosed()) {
                try (Socket sock = testServer.accept()) {
                    BufferedReader r = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.US_ASCII));
                    String reqLine = r.readLine();
                    if (reqLine == null) continue;
                    String line;
                    String accept = null;
                    while ((line = r.readLine()) != null && !line.isEmpty()) {
                        if (line.toLowerCase(Locale.US).startsWith("accept:")) {
                            accept = line.substring(7).trim();
                        }
                    }
                    receivedAcceptHeader[0] = accept;
                    requestCount[0]++;

                    OutputStream out = sock.getOutputStream();
                    if (reqLine.contains("/pkg-406")) {
                        // First request with abbreviated header returns 406; retry returns 200
                        if ("application/vnd.npm.install-v1+json".equals(accept)) {
                            String resp = "HTTP/1.1 406 Not Acceptable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                            out.write(resp.getBytes(StandardCharsets.US_ASCII));
                            out.flush();
                            continue;
                        }
                    }

                    String jsonBody = "{\"name\":\"test-pkg\",\"dist-tags\":{\"latest\":\"1.2.3\"},\"versions\":{\"1.2.3\":{\"name\":\"test-pkg\",\"version\":\"1.2.3\",\"dist\":{\"tarball\":\"" + testBaseUrl + "/tarballs/test.tgz\"}}}}";
                    byte[] bodyBytes = jsonBody.getBytes(StandardCharsets.UTF_8);
                    String resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + bodyBytes.length + "\r\nConnection: close\r\n\r\n";
                    out.write(resp.getBytes(StandardCharsets.US_ASCII));
                    out.write(bodyBytes);
                    out.flush();
                } catch (Exception ignored) {
                }
            }
        });
        sThread.setDaemon(true);
        sThread.start();

        try {
            NpmRegistryClient.setRegistryBaseUrlForTest(testBaseUrl);

            // 1. Verify abbreviated packument header is sent by default
            NpmPackageInfo info = NpmRegistryClient.fetchPackageMetadata("normal-pkg", "^1.0.0");
            assertEquals("1.2.3", info.getVersion());
            assertEquals("application/vnd.npm.install-v1+json", receivedAcceptHeader[0]);

            // 2. Verify 406 retry falls back to application/json
            requestCount[0] = 0;
            NpmPackageInfo info406 = NpmRegistryClient.fetchPackageMetadata("pkg-406", "^1.0.0");
            assertEquals("1.2.3", info406.getVersion());
            assertEquals(2, requestCount[0]);
            assertEquals("application/json", receivedAcceptHeader[0]);
        } finally {
            testServer.close();
            NpmRegistryClient.setRegistryBaseUrlForTest(null);
        }
    }

    @Test
    public void uninstallPackage_whenDirectPackageIsStillRequiredByAnotherDirectPackage_keepsItOnDisk() throws Exception {
        File nodeModules = new File(projectRoot, "node_modules");
        nodeModules.mkdirs();

        // 1. Root package.json with direct dependencies A and B
        FileUtils.writeFile(new File(projectRoot, "package.json"), "{\n"
                + "  \"name\": \"test-direct-dependency-chain\",\n"
                + "  \"version\": \"1.0.0\",\n"
                + "  \"dependencies\": {\n"
                + "    \"pkg-direct-a\": \"^1.0.0\",\n"
                + "    \"pkg-direct-b\": \"^1.0.0\"\n"
                + "  }\n"
                + "}");

        // 2. Setup lockfile where pkg-direct-b depends on pkg-direct-a
        FileUtils.writeFile(new File(projectRoot, "package-lock.json"), "{\n"
                + "  \"name\": \"test-direct-dependency-chain\",\n"
                + "  \"version\": \"1.0.0\",\n"
                + "  \"lockfileVersion\": 3,\n"
                + "  \"requires\": true,\n"
                + "  \"packages\": {\n"
                + "    \"\": {\n"
                + "      \"name\": \"test-direct-dependency-chain\",\n"
                + "      \"version\": \"1.0.0\",\n"
                + "      \"dependencies\": {\n"
                + "        \"pkg-direct-a\": \"^1.0.0\",\n"
                + "        \"pkg-direct-b\": \"^1.0.0\"\n"
                + "      }\n"
                + "    },\n"
                + "    \"node_modules/pkg-direct-a\": {\n"
                + "      \"version\": \"1.0.0\"\n"
                + "    },\n"
                + "    \"node_modules/pkg-direct-b\": {\n"
                + "      \"version\": \"1.0.0\",\n"
                + "      \"dependencies\": {\n"
                + "        \"pkg-direct-a\": \"^1.0.0\"\n"
                + "      }\n"
                + "    }\n"
                + "  }\n"
                + "}");

        // 3. Create on-disk directory trees
        File dirA = new File(nodeModules, "pkg-direct-a");
        dirA.mkdirs();
        FileUtils.writeFile(new File(dirA, "package.json"),
                "{\"name\":\"pkg-direct-a\",\"version\":\"1.0.0\",\"main\":\"index.js\"}");
        FileUtils.writeFile(new File(dirA, "index.js"), "module.exports = 'a';");

        File dirB = new File(nodeModules, "pkg-direct-b");
        dirB.mkdirs();
        FileUtils.writeFile(new File(dirB, "package.json"),
                "{\"name\":\"pkg-direct-b\",\"version\":\"1.0.0\",\"dependencies\":{\"pkg-direct-a\":\"^1.0.0\"}}");
        FileUtils.writeFile(new File(dirB, "index.js"), "module.exports = 'b';");

        File nomediaFile = new File(nodeModules, ".nomedia");
        FileUtils.writeFile(nomediaFile, "");

        // Also create a scoped folder with dotfiles to verify @scope/ dotfile preservation
        File scopeDir = new File(nodeModules, "@testscope");
        scopeDir.mkdirs();
        File hiddenFileInScope = new File(scopeDir, ".vcode_staging_temp");
        FileUtils.writeFile(hiddenFileInScope, "staging dummy");

        // 4. Uninstall direct dependency A:
        // A must be removed from package.json, but node_modules/pkg-direct-a must STILL exist because B depends on A
        PackageManagerService.getInstance().uninstallPackageSynchronously(projectRoot, "pkg-direct-a");

        Map<String, String> depsAfterA = PackageJsonSync.getDependencies(projectRoot);
        assertFalse("pkg-direct-a must be removed from root package.json", depsAfterA.containsKey("pkg-direct-a"));
        assertTrue("pkg-direct-b must remain in root package.json", depsAfterA.containsKey("pkg-direct-b"));

        assertTrue("node_modules/pkg-direct-a/ MUST STILL EXIST on disk because pkg-direct-b still depends on it",
                dirA.exists());
        assertTrue(new File(dirA, "package.json").exists());

        JSONObject lockAfterA = PackageLockJsonSync.readPackageLockJson(projectRoot);
        assertNotNull(lockAfterA);
        JSONObject pkgsAfterA = lockAfterA.getJSONObject("packages");
        assertTrue("packages[\"node_modules/pkg-direct-a\"] must remain in package-lock.json",
                pkgsAfterA.has("node_modules/pkg-direct-a"));
        assertTrue(".nomedia shield must be preserved in node_modules", nomediaFile.exists());
        assertTrue("Dotfiles inside @scope/ must never be pruned", hiddenFileInScope.exists());

        // 5. Uninstall direct dependency B:
        // Now both B and A become unreachable and must both be pruned cleanly
        PackageManagerService.getInstance().uninstallPackageSynchronously(projectRoot, "pkg-direct-b");

        Map<String, String> depsAfterB = PackageJsonSync.getDependencies(projectRoot);
        assertFalse(depsAfterB.containsKey("pkg-direct-b"));
        assertFalse("node_modules/pkg-direct-b/ must be deleted", dirB.exists());
        assertFalse("node_modules/pkg-direct-a/ must now be pruned since B was removed", dirA.exists());

        JSONObject lockAfterB = PackageLockJsonSync.readPackageLockJson(projectRoot);
        assertNotNull(lockAfterB);
        JSONObject pkgsAfterB = lockAfterB.getJSONObject("packages");
        assertFalse(pkgsAfterB.has("node_modules/pkg-direct-b"));
        assertFalse(pkgsAfterB.has("node_modules/pkg-direct-a"));

        assertTrue(".nomedia shield must still remain intact", nomediaFile.exists());
        assertTrue("Dotfiles inside @scope/ must still remain intact", hiddenFileInScope.exists());
    }

    private static void closeAllOpenDocuments() {
        DocumentStore store = DocumentStore.getInstance();
        for (String path : store.getOpenDocumentPaths()) {
            store.closeDocument(path);
        }
    }
}

