package com.cocode.vcode.ide.core.lsp.resolution;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class PackageLockSyncTest {

    private File testProjectDir;
    private PackageManifestCache cache;

    @Before
    public void setUp() {
        cache = PackageManifestCache.getInstance();
        cache.clear();

        File baseTemp = new File(System.getProperty("java.io.tmpdir"), "vcode_lock_test_" + System.currentTimeMillis());
        testProjectDir = new File(baseTemp, "project");
        testProjectDir.mkdirs();
    }

    @After
    public void tearDown() {
        deleteDir(testProjectDir.getParentFile());
        cache.clear();
    }

    private void deleteDir(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isDirectory()) deleteDir(f);
                else f.delete();
            }
        }
        dir.delete();
    }

    private void writeFile(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (FileWriter writer = new FileWriter(file)) {
            writer.write(content);
        }
    }

    @Test
    public void testParsePackageLock_LockfileVersion3() throws IOException {
        File lockFile = new File(testProjectDir, "package-lock.json");
        String lockJson = "{\n" +
                "  \"name\": \"my-app\",\n" +
                "  \"version\": \"1.0.0\",\n" +
                "  \"lockfileVersion\": 3,\n" +
                "  \"packages\": {\n" +
                "    \"\": {\n" +
                "      \"name\": \"my-app\",\n" +
                "      \"version\": \"1.0.0\"\n" +
                "    },\n" +
                "    \"node_modules/axios\": {\n" +
                "      \"version\": \"1.6.2\",\n" +
                "      \"resolved\": \"https://registry.npmjs.org/axios/-/axios-1.6.2.tgz\"\n" +
                "    },\n" +
                "    \"node_modules/lodash\": {\n" +
                "      \"version\": \"4.17.21\",\n" +
                "      \"resolved\": \"https://registry.npmjs.org/lodash/-/lodash-4.17.21.tgz\"\n" +
                "    },\n" +
                "    \"node_modules/@types/react\": {\n" +
                "      \"version\": \"18.2.37\"\n" +
                "    }\n" +
                "  }\n" +
                "}";
        writeFile(lockFile, lockJson);

        Set<String> installed = cache.getInstalledPackages(testProjectDir);
        assertNotNull(installed);
        assertTrue(installed.contains("axios"));
        assertTrue(installed.contains("lodash"));
        assertTrue(installed.contains("@types/react"));

        assertEquals("1.6.2", cache.getPackageVersion(testProjectDir, "axios"));
        assertEquals("4.17.21", cache.getPackageVersion(testProjectDir, "lodash"));
        assertEquals("18.2.37", cache.getPackageVersion(testProjectDir, "@types/react"));
    }

    @Test
    public void testParsePackageLock_LockfileVersion1() throws IOException {
        File lockFile = new File(testProjectDir, "package-lock.json");
        String lockJson = "{\n" +
                "  \"name\": \"legacy-app\",\n" +
                "  \"version\": \"1.0.0\",\n" +
                "  \"lockfileVersion\": 1,\n" +
                "  \"dependencies\": {\n" +
                "    \"express\": {\n" +
                "      \"version\": \"4.18.2\"\n" +
                "    },\n" +
                "    \"chalk\": {\n" +
                "      \"version\": \"4.1.2\"\n" +
                "    }\n" +
                "  }\n" +
                "}";
        writeFile(lockFile, lockJson);

        Set<String> installed = cache.getInstalledPackages(testProjectDir);
        assertNotNull(installed);
        assertTrue(installed.contains("express"));
        assertTrue(installed.contains("chalk"));

        assertEquals("4.18.2", cache.getPackageVersion(testProjectDir, "express"));
        assertEquals("4.1.2", cache.getPackageVersion(testProjectDir, "chalk"));
    }

    @Test
    public void testFallbackToPackageJson_WhenNoLockfile() throws IOException {
        File pkgJson = new File(testProjectDir, "package.json");
        String content = "{\n" +
                "  \"name\": \"fallback-app\",\n" +
                "  \"dependencies\": {\n" +
                "    \"vue\": \"^3.3.4\"\n" +
                "  },\n" +
                "  \"devDependencies\": {\n" +
                "    \"typescript\": \"^5.2.2\"\n" +
                "  }\n" +
                "}";
        writeFile(pkgJson, content);

        Set<String> installed = cache.getInstalledPackages(testProjectDir);
        assertNotNull(installed);
        assertTrue(installed.contains("vue"));
        assertTrue(installed.contains("typescript"));

        assertEquals("^3.3.4", cache.getPackageVersion(testProjectDir, "vue"));
        assertEquals("^5.2.2", cache.getPackageVersion(testProjectDir, "typescript"));
    }

    @Test
    public void testManifestCacheBoundedSizeAndInvalidation() throws IOException {
        // Create 300 package directories to test LRU bound
        for (int i = 0; i < 300; i++) {
            File pkgDir = new File(testProjectDir, "pkg_" + i);
            pkgDir.mkdirs();
            writeFile(new File(pkgDir, "package.json"), "{\n" +
                    "  \"name\": \"pkg-" + i + "\",\n" +
                    "  \"version\": \"1.0." + i + "\",\n" +
                    "  \"main\": \"index.js\"\n" +
                    "}");
            cache.getManifest(pkgDir);
        }

        // Cache size must not exceed MAX_CACHE_ENTRIES (256)
        assertTrue("Cache size must be <= 256", cache.size() <= 256);

        // Invalidation clears all entries
        cache.clear();
        assertEquals(0, cache.size());
    }
}
