package com.cocode.vcode.ide.core.navigation;

import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.servers.JsLspServer;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.utils.FileUtils;

import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying precise JavaScript and TypeScript import specifier detection,
 * cross-platform file URI normalization, and cross-file symbol definition jumps.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class ImportNavigationTest {

    private JsLspServer jsLspServer;

    @Before
    public void setUp() {
        jsLspServer = new JsLspServer(RuntimeEnvironment.getApplication());
    }

    @Test
    public void testFindImportSpecifierOnLine() {
        String line = "import { calculateTotal, data } from './utils/utils.js';";

        int posCalculateTotal = line.indexOf("calculateTotal");
        assertNull(LanguageServiceFacade.findImportSpecifierOnLine(line, posCalculateTotal));

        int posData = line.indexOf("data");
        assertNull(LanguageServiceFacade.findImportSpecifierOnLine(line, posData));

        int posFrom = line.indexOf("from");
        assertEquals("./utils/utils.js", LanguageServiceFacade.findImportSpecifierOnLine(line, posFrom));

        int posPath = line.indexOf("./utils/utils.js");
        assertEquals("./utils/utils.js", LanguageServiceFacade.findImportSpecifierOnLine(line, posPath));
    }

    @Test
    public void testMultiLineImportSpecifier() {
        String line = "} from './utils/utils.js';";

        int posBrace = line.indexOf("}");
        assertNull(LanguageServiceFacade.findImportSpecifierOnLine(line, posBrace));

        int posFrom = line.indexOf("from");
        assertEquals("./utils/utils.js", LanguageServiceFacade.findImportSpecifierOnLine(line, posFrom));

        int posPath = line.indexOf("./utils/utils.js");
        assertEquals("./utils/utils.js", LanguageServiceFacade.findImportSpecifierOnLine(line, posPath));
    }

    @Test
    public void testFileFromUriNormalization() {
        File f1 = FileUtils.fileFromUri("file:///C:/Users/ADMIN/test.js");
        assertNotNull(f1);
        assertEquals("C:\\Users\\ADMIN\\test.js", f1.getAbsolutePath());

        File f2 = FileUtils.fileFromUri("file://C:/Users/ADMIN/test.js");
        assertNotNull(f2);
        assertEquals("C:\\Users\\ADMIN\\test.js", f2.getAbsolutePath());

        File f3 = FileUtils.fileFromUri("file:/C:/Users/ADMIN/test.js");
        assertNotNull(f3);
        assertEquals("C:\\Users\\ADMIN\\test.js", f3.getAbsolutePath());

        File f4 = FileUtils.fileFromUri("file:///workspace/project/test%20file.js");
        assertNotNull(f4);
        assertTrue(f4.getAbsolutePath().contains("test file.js"));
    }

    @Test
    public void testCrossFileSymbolDefinitionResolution() throws Exception {
        File tempDir = File.createTempFile("vcode_test_", "");
        tempDir.delete();
        tempDir.mkdirs();

        File utilsFile = new File(tempDir, "utils.js");
        String utilsCode = "export function calculateTotal(items) {\n    return 42;\n}\n";
        FileUtils.writeFile(utilsFile, utilsCode);

        File mainFile = new File(tempDir, "main.js");
        String mainCode = "import { calculateTotal } from './utils.js';\nlet res = calculateTotal([]);\n";
        FileUtils.writeFile(mainFile, mainCode);

        TextSnapshot utilsDoc = new TextSnapshot(utilsFile.getAbsolutePath(), 1, "javascript", utilsCode);
        TextSnapshot mainDoc = new TextSnapshot(mainFile.getAbsolutePath(), 1, "javascript", mainCode);

        WorkspaceIndex.getInstance().updateDocument(utilsDoc);
        WorkspaceIndex.getInstance().updateDocument(mainDoc);

        int symOffset = mainCode.indexOf("calculateTotal");
        LspPosition symPos = mainDoc.toPosition(symOffset);
        LspLocation symLoc = jsLspServer.definition(mainDoc, symPos);

        assertNotNull(symLoc);
        assertEquals(utilsFile.getAbsolutePath(), symLoc.uri);
        assertEquals(0, symLoc.range.start.line);

        int callOffset = mainCode.lastIndexOf("calculateTotal");
        LspPosition callPos = mainDoc.toPosition(callOffset);
        LspLocation callLoc = jsLspServer.definition(mainDoc, callPos);

        assertNotNull(callLoc);
        assertEquals(utilsFile.getAbsolutePath(), callLoc.uri);
        assertEquals(0, callLoc.range.start.line);

        int pathOffset = mainCode.indexOf("./utils.js");
        LspPosition pathPos = mainDoc.toPosition(pathOffset);
        LspLocation pathLoc = jsLspServer.definition(mainDoc, pathPos);

        assertNotNull(pathLoc);
        assertEquals(utilsFile.getAbsolutePath(), pathLoc.uri);

        utilsFile.delete();
        mainFile.delete();
        tempDir.delete();
    }

    @Test
    public void testMultiSymbolImportDefinitionResolution() throws Exception {
        File tempDir = File.createTempFile("vcode_test_multi_", "");
        tempDir.delete();
        tempDir.mkdirs();

        File utilsFile = new File(tempDir, "utils.js");
        String utilsCode = "export function calculateTotal(items) {\n    return 42;\n}\nexport const data = [1, 2, 3];\n";
        FileUtils.writeFile(utilsFile, utilsCode);

        File mainFile = new File(tempDir, "main.js");
        String mainCode = "import {\n       calculateTotal,\n       data\n} from './utils.js';\nlet res = calculateTotal(data);\n";
        FileUtils.writeFile(mainFile, mainCode);

        TextSnapshot utilsDoc = new TextSnapshot(utilsFile.getAbsolutePath(), 1, "javascript", utilsCode);
        TextSnapshot mainDoc = new TextSnapshot(mainFile.getAbsolutePath(), 1, "javascript", mainCode);

        WorkspaceIndex.getInstance().updateDocument(utilsDoc);
        WorkspaceIndex.getInstance().updateDocument(mainDoc);

        int calcOffset = mainCode.indexOf("calculateTotal");
        LspPosition calcPos = mainDoc.toPosition(calcOffset);
        LspLocation calcLoc = jsLspServer.definition(mainDoc, calcPos);

        assertNotNull("Definition for calculateTotal must not be null", calcLoc);
        assertEquals(utilsFile.getAbsolutePath(), calcLoc.uri);
        assertEquals(0, calcLoc.range.start.line);

        int dataOffset = mainCode.indexOf("data");
        LspPosition dataPos = mainDoc.toPosition(dataOffset);
        LspLocation dataLoc = jsLspServer.definition(mainDoc, dataPos);

        assertNotNull("Definition for data must not be null", dataLoc);
        assertEquals(utilsFile.getAbsolutePath(), dataLoc.uri);
        assertEquals(3, dataLoc.range.start.line);

        utilsFile.delete();
        mainFile.delete();
        tempDir.delete();
    }

    @Test
    public void testTimestampCacheInvalidation() throws Exception {
        File tempDir = File.createTempFile("vcode_test_cache_", "");
        tempDir.delete();
        tempDir.mkdirs();

        File utilsFile = new File(tempDir, "utils.js");
        String v1Code = "export function calculateTotal() {\n    return 1;\n}\n";
        FileUtils.writeFile(utilsFile, v1Code);
        utilsFile.setLastModified(System.currentTimeMillis() - 10000);

        File mainFile = new File(tempDir, "main.js");
        String mainCode = "import { calculateTotal } from './utils.js';\ncalculateTotal();\n";
        FileUtils.writeFile(mainFile, mainCode);

        TextSnapshot mainDoc = new TextSnapshot(mainFile.getAbsolutePath(), 1, "javascript", mainCode);
        WorkspaceIndex.getInstance().updateDocument(mainDoc);

        // Initial resolution using disk file
        int offset = mainCode.indexOf("calculateTotal");
        LspLocation loc1 = jsLspServer.definition(mainDoc, mainDoc.toPosition(offset));
        assertNotNull(loc1);
        assertEquals(0, loc1.range.start.line);

        // Now update utils.js on disk (e.g. add comments or lines above calculateTotal)
        Thread.sleep(50);
        String v2Code = "// New header comment line\n// Second comment line\nexport function calculateTotal() {\n    return 2;\n}\n";
        FileUtils.writeFile(utilsFile, v2Code);
        utilsFile.setLastModified(System.currentTimeMillis() + 1000);

        // Without clearing .vcode/cache manually, the new timestamp should invalidate stale AST
        LspLocation loc2 = jsLspServer.definition(mainDoc, mainDoc.toPosition(offset));
        assertNotNull(loc2);
        assertEquals(2, loc2.range.start.line);

        utilsFile.delete();
        mainFile.delete();
        tempDir.delete();
    }

    @Test
    public void testFirstLineSymbolNavigationAndIndexMutualExclusion() throws Exception {
        File tempDir = File.createTempFile("vcode_test_line1_", "");
        tempDir.delete();
        tempDir.mkdirs();

        File mathFile = new File(tempDir, "math.js");
        // Function add declared on the very first line (zero-indexed line 0, 1-based line 1)
        String mathCode = "export function add(a, b) {\n    return a + b;\n}\n";
        FileUtils.writeFile(mathFile, mathCode);

        File appFile = new File(tempDir, "app.js");
        String appCode = "import { add } from './math.js';\nlet sum = add(1, 2);\n";
        FileUtils.writeFile(appFile, appCode);

        TextSnapshot mathDoc = new TextSnapshot(mathFile.getAbsolutePath(), 1, "javascript", mathCode);
        TextSnapshot appDoc = new TextSnapshot(appFile.getAbsolutePath(), 1, "javascript", appCode);

        WorkspaceIndex.getInstance().updateDocument(mathDoc);
        WorkspaceIndex.getInstance().updateDocument(appDoc);

        // 1. Verify cross-file definition jump targeting symbol on line 0 returns non-empty range
        int symOffset = appCode.indexOf("add");
        LspPosition symPos = appDoc.toPosition(symOffset);
        LspLocation loc = jsLspServer.definition(appDoc, symPos);

        assertNotNull("Definition location must not be null", loc);
        assertEquals(mathFile.getAbsolutePath(), loc.uri);
        assertNotNull("Location range must not be null", loc.range);
        assertNotNull("Location range start must not be null", loc.range.start);
        assertNotNull("Location range end must not be null", loc.range.end);
        assertEquals("Start line must be 0 for first line declaration", 0, loc.range.start.line);
        assertTrue("End character must be greater than 0", loc.range.end.character > 0);

        // Verify hasSpecificSymbolRange evaluates to true even though start.line == 0
        boolean hasSpecificSymbolRange = loc.range != null 
                && ((loc.range.start != null && loc.range.start.line > 0)
                || (loc.range.end != null && (loc.range.end.line > 0 || loc.range.end.character > 0)));
        assertTrue("hasSpecificSymbolRange must be true for line 0 symbol definitions", hasSpecificSymbolRange);

        int line = loc.range.start != null ? loc.range.start.line + 1 : 1;
        assertEquals(1, line);

        // 2. Verify mutual atomic exclusion between buildIndex and indexProjectIncremental
        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        wis.clear();

        assertFalse("Initial isBuilding state must be false", wis.isBuilding());
        assertFalse("Initial isIncrementalScanRunning state must be false", wis.isIncrementalScanRunning());

        // Calling buildIndex transitions isBuilding synchronously before dispatching to I/O pool
        wis.buildIndex(tempDir);
        assertTrue("buildIndex must immediately set isBuilding to true", wis.isBuilding());

        // Calling indexProjectIncremental back-to-back while isBuilding is true must immediately yield
        AtomicBoolean incrementalCompleted = new AtomicBoolean(false);
        wis.indexProjectIncremental(tempDir, () -> incrementalCompleted.set(true));
        assertFalse("indexProjectIncremental must not run concurrently while buildIndex is active", wis.isIncrementalScanRunning());

        // Reset and test reciprocal exclusion: indexProjectIncremental active prevents buildIndex
        wis.clear();
        wis.indexProjectIncremental(tempDir);
        assertTrue("indexProjectIncremental must immediately set isIncrementalScanRunning to true", wis.isIncrementalScanRunning());

        AtomicBoolean buildCompleted = new AtomicBoolean(false);
        wis.buildIndex(tempDir, () -> buildCompleted.set(true));
        assertFalse("buildIndex must not run concurrently while incremental scan is active", wis.isBuilding());

        wis.clear();
        mathFile.delete();
        appFile.delete();
        tempDir.delete();
    }
}
