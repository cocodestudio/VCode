package com.cocode.vcode.ide.core.lsp.resolution;

import com.cocode.vcode.ide.core.vfs.VirtualFile;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public class BundlerResolutionProfileTest {

    private File testProjectDir;
    private File srcDir;
    private File nodeModulesDir;
    private BundlerResolutionProfile profile;

    @Before
    public void setUp() throws Exception {
        PackageManifestCache.getInstance().clear();
        profile = BundlerResolutionProfile.getInstance();

        File baseTemp = new File(System.getProperty("java.io.tmpdir"), "vcode_bundler_test_" + System.currentTimeMillis());
        testProjectDir = new File(baseTemp, "project");
        srcDir = new File(testProjectDir, "src");
        nodeModulesDir = new File(testProjectDir, "node_modules");

        srcDir.mkdirs();
        nodeModulesDir.mkdirs();
    }

    @After
    public void tearDown() {
        deleteDir(testProjectDir.getParentFile());
        PackageManifestCache.getInstance().clear();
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
    public void testRelativeResolution_ExactAndExtensionProbing() throws IOException {
        File mainJs = new File(srcDir, "main.js");
        writeFile(mainJs, "import './helper.js'; import './service';");

        File helperJs = new File(srcDir, "helper.js");
        writeFile(helperJs, "export const helper = true;");

        File serviceTs = new File(srcDir, "service.ts");
        writeFile(serviceTs, "export const service = 42;");

        VirtualFile fromVf = VirtualFile.fromFile(mainJs);

        // Exact match
        VirtualFile resolvedHelper = profile.resolveImport(fromVf, "./helper.js");
        assertNotNull(resolvedHelper);
        assertEquals(helperJs.getCanonicalPath(), resolvedHelper.toJavaFile().getCanonicalPath());

        // Extension probing (.ts)
        VirtualFile resolvedService = profile.resolveImport(fromVf, "./service");
        assertNotNull(resolvedService);
        assertEquals(serviceTs.getCanonicalPath(), resolvedService.toJavaFile().getCanonicalPath());
    }

    @Test
    public void testRelativeResolution_Node16EsmJsToTsMapping() throws IOException {
        File mainTs = new File(srcDir, "main.ts");
        writeFile(mainTs, "import './component.js';");

        File componentTs = new File(srcDir, "component.ts");
        writeFile(componentTs, "export const component = 'test';");

        VirtualFile fromVf = VirtualFile.fromFile(mainTs);

        VirtualFile resolved = profile.resolveImport(fromVf, "./component.js");
        assertNotNull(resolved);
        assertEquals(componentTs.getCanonicalPath(), resolved.toJavaFile().getCanonicalPath());
    }

    @Test
    public void testRelativeResolution_DirectoryIndex() throws IOException {
        File mainJs = new File(srcDir, "main.js");
        writeFile(mainJs, "import './components';");

        File componentsDir = new File(srcDir, "components");
        File indexTsx = new File(componentsDir, "index.tsx");
        writeFile(indexTsx, "export const App = () => null;");

        VirtualFile fromVf = VirtualFile.fromFile(mainJs);

        VirtualFile resolved = profile.resolveImport(fromVf, "./components");
        assertNotNull(resolved);
        assertEquals(indexTsx.getCanonicalPath(), resolved.toJavaFile().getCanonicalPath());
    }

    @Test
    public void testBarePackageResolution_ModuleField() throws IOException {
        File mainJs = new File(srcDir, "main.js");
        writeFile(mainJs, "import axios from 'axios';");

        File axiosDir = new File(nodeModulesDir, "axios");
        File axiosPkgJson = new File(axiosDir, "package.json");
        writeFile(axiosPkgJson, "{\n" +
                "  \"name\": \"axios\",\n" +
                "  \"version\": \"1.6.0\",\n" +
                "  \"main\": \"index.js\",\n" +
                "  \"module\": \"index.mjs\"\n" +
                "}");

        File indexMjs = new File(axiosDir, "index.mjs");
        writeFile(indexMjs, "export default {};");

        VirtualFile fromVf = VirtualFile.fromFile(mainJs);

        VirtualFile resolved = profile.resolveImport(fromVf, "axios");
        assertNotNull(resolved);
        assertEquals(indexMjs.getCanonicalPath(), resolved.toJavaFile().getCanonicalPath());
    }

    @Test
    public void testBarePackageResolution_ModernExportsMapping() throws IOException {
        File mainJs = new File(srcDir, "main.js");
        writeFile(mainJs, "import { get } from 'lodash-es';");

        File lodashDir = new File(nodeModulesDir, "lodash-es");
        File pkgJson = new File(lodashDir, "package.json");
        writeFile(pkgJson, "{\n" +
                "  \"name\": \"lodash-es\",\n" +
                "  \"version\": \"4.17.21\",\n" +
                "  \"exports\": {\n" +
                "    \".\": {\n" +
                "      \"import\": \"./lodash.js\",\n" +
                "      \"require\": \"./lodash.cjs\"\n" +
                "    },\n" +
                "    \"./*\": \"./*.js\"\n" +
                "  }\n" +
                "}");

        File lodashJs = new File(lodashDir, "lodash.js");
        writeFile(lodashJs, "export const lodash = true;");

        File mapJs = new File(lodashDir, "map.js");
        writeFile(mapJs, "export const map = () => [];");

        VirtualFile fromVf = VirtualFile.fromFile(mainJs);

        // Root condition resolution (import -> lodash.js)
        VirtualFile resolvedRoot = profile.resolveImport(fromVf, "lodash-es");
        assertNotNull(resolvedRoot);
        assertEquals(lodashJs.getCanonicalPath(), resolvedRoot.toJavaFile().getCanonicalPath());

        // Wildcard subpath resolution
        VirtualFile resolvedSub = profile.resolveImport(fromVf, "lodash-es/map");
        assertNotNull(resolvedSub);
        assertEquals(mapJs.getCanonicalPath(), resolvedSub.toJavaFile().getCanonicalPath());
    }

    @Test
    public void testResolveTypeDefinition_InPackageAndAtTypes() throws IOException {
        File mainTs = new File(srcDir, "main.ts");
        writeFile(mainTs, "import React from 'react'; import axios from 'axios';");

        // 1. axios with package.json types field
        File axiosDir = new File(nodeModulesDir, "axios");
        writeFile(new File(axiosDir, "package.json"), "{\n" +
                "  \"name\": \"axios\",\n" +
                "  \"types\": \"index.d.ts\"\n" +
                "}");
        File axiosDts = new File(axiosDir, "index.d.ts");
        writeFile(axiosDts, "export interface AxiosInstance {}");

        // 2. react with @types/react/index.d.ts
        File atTypesReactDir = new File(nodeModulesDir, "@types/react");
        File reactDts = new File(atTypesReactDir, "index.d.ts");
        writeFile(reactDts, "export namespace React {}");

        VirtualFile fromVf = VirtualFile.fromFile(mainTs);

        VirtualFile resolvedAxiosTypes = profile.resolveTypeDefinition(fromVf, "axios");
        assertNotNull(resolvedAxiosTypes);
        assertEquals(axiosDts.getCanonicalPath(), resolvedAxiosTypes.toJavaFile().getCanonicalPath());

        VirtualFile resolvedReactTypes = profile.resolveTypeDefinition(fromVf, "react");
        assertNotNull(resolvedReactTypes);
        assertEquals(reactDts.getCanonicalPath(), resolvedReactTypes.toJavaFile().getCanonicalPath());
    }
}
