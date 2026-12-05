package com.cocode.vcode.ide.core.diagnostic;

import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsLinter;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.language.ts.TsLinter;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies {@link UndeclaredVariableRule} standard global seeding and cross-file
 * {@link WorkspaceIndexService} lookups across rule, JS linter, and TS linter paths.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class UndeclaredVariableRuleTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private UndeclaredVariableRule rule;

    @Before
    public void setUp() {
        WorkspaceIndexService.getInstance().clear();
        rule = new UndeclaredVariableRule();
    }

    @After
    public void tearDown() {
        WorkspaceIndexService.getInstance().clear();
    }

    private static List<Diagnostic> runRule(UndeclaredVariableRule rule, File file, String source, String lang) {
        VirtualFile vFile = VirtualFile.fromFile(file);
        com.cocode.vcode.ide.core.diagnostic.util.TokenStream tokens = JsLexer.tokenize(source);
        JsSyntaxTree tree = JsParser.parseFull(source, tokens);
        if (tree != null) {
            tree.buildNodesByOffset();
        }
        ScopeTree scopeTree = ScopeTree.build(tree);
        ParseResult parse = new ParseResult(file, source, tokens, tree, scopeTree, ParseResult.MODE_FULL);
        DiagnosticCollector collector = new DiagnosticCollector();
        rule.check(vFile, parse, collector, null);
        return collector.getDiagnostics();
    }

    private static void writeFile(File target, String content) throws IOException {
        try (FileWriter writer = new FileWriter(target)) {
            writer.write(content);
        }
    }

    @Test
    public void testRootScopeSeedContainsAllRequiredStandardGlobals() {
        ScopeTree seed = rule.getRootScopeSeed();
        assertNotNull(seed);

        List<String> requiredGlobals = Arrays.asList(
                "window", "document", "console", "fetch", "localStorage", "sessionStorage",
                "setTimeout", "setInterval", "clearTimeout", "clearInterval",
                "requestAnimationFrame", "cancelAnimationFrame",
                "JSON", "Math", "Object", "Array", "String", "Number", "Boolean",
                "Promise", "RegExp", "Error", "Map", "Set", "WeakMap", "WeakSet",
                "Proxy", "Reflect", "Symbol", "BigInt",
                "module", "exports", "require", "__dirname", "__filename",
                "global", "globalThis", "self", "importScripts", "process", "Buffer"
        );

        for (String symbol : requiredGlobals) {
            assertNotNull("Expected root scope seed to include global '" + symbol + "'",
                    seed.symbols.get(symbol));
            assertTrue("Expected getStandardGlobals() to include '" + symbol + "'",
                    UndeclaredVariableRule.getStandardGlobals().contains(symbol));
        }
    }

    @Test
    public void testStandardGlobalsProduceZeroFalsePositivesWhileUnknownStillFlagged() throws IOException {
        File jsFile = tempFolder.newFile("globals_check.js");
        File tsFile = tempFolder.newFile("globals_check.ts");

        String code = ""
                + "window.title = document.body.tagName;\n"
                + "console.log(fetch('/api'));\n"
                + "localStorage.setItem('k', JSON.stringify({ max: Math.max(1, 2) }));\n"
                + "sessionStorage.removeItem('k');\n"
                + "const t1 = setTimeout(() => {}, 10);\n"
                + "clearTimeout(t1);\n"
                + "const t2 = setInterval(() => {}, 10);\n"
                + "clearInterval(t2);\n"
                + "const raf = requestAnimationFrame(() => {});\n"
                + "cancelAnimationFrame(raf);\n"
                + "const vals = Object.keys(Array.from([String(1), Number('2'), Boolean(1)]));\n"
                + "const asyncRes = Promise.resolve(vals);\n"
                + "const rx = new RegExp('ab');\n"
                + "const err = new Error('boom');\n"
                + "const map = new Map();\n"
                + "const set = new Set();\n"
                + "const wmap = new WeakMap();\n"
                + "const wset = new WeakSet();\n"
                + "const pxy = new Proxy({}, {});\n"
                + "const refVal = Reflect.get(pxy, 'a');\n"
                + "const sym = Symbol('s');\n"
                + "const big = BigInt(42);\n"
                + "const modPath = __dirname + __filename;\n"
                + "const fsMod = require('fs');\n"
                + "module.exports = { modPath, fsMod, asyncRes, rx, err, map, set, wmap, wset, refVal, sym, big };\n"
                + "exports.envName = globalThis && global && self && process && Buffer.from('ok');\n"
                + "if (typeof importScripts === 'function') { importScripts('worker.js'); }\n"
                + "definitelyUndeclaredSymbol();\n";

        List<Diagnostic> ruleDiags = runRule(rule, jsFile, code, "javascript");
        assertTrue("Expected JS_UNDEFINED_VARIABLE only for truly undefined identifier, got: " + ruleDiags.size(),
                ruleDiags.size() == 1 && ruleDiags.get(0).message.contains("definitelyUndeclaredSymbol"));

        List<Problem> jsProblems = JsLinter.analyze(jsFile, code);
        long jsUndefCount = jsProblems.stream()
                .filter(p -> "JS_UNDEFINED_VARIABLE".equals(p.getCode()))
                .count();
        assertTrue("Expected exactly 1 undeclared problem in JsLinter, got: " + jsUndefCount, jsUndefCount == 1);
        assertTrue(jsProblems.stream().anyMatch(p ->
                "JS_UNDEFINED_VARIABLE".equals(p.getCode()) && p.getMessage().contains("definitelyUndeclaredSymbol")));

        List<Problem> tsProblems = TsLinter.analyze(tsFile, code);
        long tsUndefCount = tsProblems.stream()
                .filter(p -> "JS_UNDEFINED_VARIABLE".equals(p.getCode()))
                .count();
        assertTrue("Expected exactly 1 undeclared problem in TsLinter, got: " + tsUndefCount, tsUndefCount == 1);
        assertTrue(tsProblems.stream().anyMatch(p ->
                "JS_UNDEFINED_VARIABLE".equals(p.getCode()) && p.getMessage().contains("definitelyUndeclaredSymbol")));
    }

    @Test
    public void testWorkspaceIndexCrossFileExportsSuppressFalsePositives() throws IOException {
        File utilsFile = tempFolder.newFile("utils.js");
        File mainFile = tempFolder.newFile("main.js");

        writeFile(utilsFile,
                "export const API_ENDPOINT = '/v1';\n"
                        + "function sharedHelper(x) { return x * 2; }\n"
                        + "class SharedService {}\n");

        String mainSource =
                "const url = API_ENDPOINT;\n"
                        + "const val = sharedHelper(21);\n"
                        + "const svc = new SharedService();\n"
                        + "const wrongCase = sharedhelper(1);\n"
                        + "const bogus = missingWorkspaceSymbol();\n";
        writeFile(mainFile, mainSource);

        // Index utils.js into WorkspaceIndexService without adding explicit imports in main.js
        WorkspaceIndexService.getInstance().indexFileSyncForTest(utilsFile);

        List<Diagnostic> ruleDiags = runRule(rule, mainFile, mainSource, "javascript");
        assertFalse("Expected missing symbols to still trigger diagnostics", ruleDiags.isEmpty());
        for (Diagnostic d : ruleDiags) {
            assertFalse("API_ENDPOINT from utils.js must not be flagged", d.message.contains("API_ENDPOINT"));
            assertFalse("sharedHelper from utils.js must not be flagged", d.message.contains("sharedHelper"));
            assertFalse("SharedService from utils.js must not be flagged", d.message.contains("SharedService"));
        }
        assertTrue("Case-mismatched identifier must remain flagged",
                ruleDiags.stream().anyMatch(d -> d.message.contains("sharedhelper")));
        assertTrue("Truly missing identifier must remain flagged",
                ruleDiags.stream().anyMatch(d -> d.message.contains("missingWorkspaceSymbol")));

        // JsLinter must apply the exact same WorkspaceIndexService suppression
        List<Problem> jsProblems = JsLinter.analyze(mainFile, mainSource);
        assertFalse(jsProblems.stream().anyMatch(p -> p.getMessage().contains("API_ENDPOINT")));
        assertFalse(jsProblems.stream().anyMatch(p -> p.getMessage().contains("sharedHelper")));
        assertFalse(jsProblems.stream().anyMatch(p -> p.getMessage().contains("SharedService")));
        assertTrue(jsProblems.stream().anyMatch(p -> p.getMessage().contains("sharedhelper")));
        assertTrue(jsProblems.stream().anyMatch(p -> p.getMessage().contains("missingWorkspaceSymbol")));
    }

    @Test
    public void testSameFileEntryInWorkspaceIndexDoesNotSuppressLocalError() throws IOException {
        File selfFile = tempFolder.newFile("self_only.js");
        writeFile(selfFile, "function removedLocalHelper() { return 1; }\n");

        // Index the stale on-disk copy of self_only.js first
        WorkspaceIndexService.getInstance().indexFileSyncForTest(selfFile);

        // Unsaved editor buffer removed removedLocalHelper() — it must NOT be treated as a workspace global from self_only.js
        String editedSource = "const out = removedLocalHelper();\n";
        List<Diagnostic> diags = runRule(rule, selfFile, editedSource, "javascript");
        assertTrue("Deleted local function present only in same file's stale index must be flagged",
                diags.stream().anyMatch(d ->
                        "JS_UNDEFINED_VARIABLE".equals(d.code) && d.message.contains("removedLocalHelper")));
    }
}
