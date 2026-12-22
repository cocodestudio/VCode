package com.cocode.vcode.ide.core.language.html;

import com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end pure-JVM tests for HTML single-script, multi-inline-script, and external
 * {@code <script src="...">} JS/TS code completions through {@link HtmlAutoCompleteEngine}.
 */
public class HtmlMultiScriptCompletionTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File projectRoot;
    private HtmlAutoCompleteEngine engine;
    private WorkspaceIndex index;
    private String prevProjectRoot;

    @Before
    public void setUp() throws IOException {
        JsAutoCompleteEngine.clearAnalysisCache();
        projectRoot = tempFolder.newFolder("site");
        index = WorkspaceIndex.getInstance();
        prevProjectRoot = index.getProjectRoot();
        index.setProjectRoot(projectRoot.getAbsolutePath());
        engine = new HtmlAutoCompleteEngine();
    }

    @After
    public void tearDown() {
        JsAutoCompleteEngine.clearAnalysisCache();
        index.setProjectRoot(prevProjectRoot);
    }

    private File writeFile(String relPath, String content) throws IOException {
        File file = new File(projectRoot, relPath);
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            assertTrue(parent.mkdirs());
        }
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private List<CompletionItem> completeAtMarker(File htmlFile, String htmlWithMarker) {
        int cursor = htmlWithMarker.indexOf('|');
        assertTrue("HTML test fixture must contain '|' cursor marker", cursor >= 0);
        String html = htmlWithMarker.substring(0, cursor) + htmlWithMarker.substring(cursor + 1);
        engine.setCurrentFile(htmlFile);
        List<CompletionItem> items = engine.getSuggestions(html, cursor);
        assertNotNull(items);
        return items;
    }

    private static Set<String> labels(List<CompletionItem> items) {
        Set<String> out = new HashSet<>();
        for (CompletionItem ci : items) {
            if (ci != null && ci.getLabel() != null) {
                out.add(ci.getLabel());
            }
        }
        return out;
    }

    @Test
    public void exactUserReproBareAndMemberAccessFromLinkedAppJs() throws IOException {
        writeFile("app.js", "const name = \"Adeel\";\n");
        File htmlFile = writeFile("index.html", "");

        Set<String> bare = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script>\n<script>n|</script>"));
        assertTrue("Bare identifier completion should suggest 'name', got: " + bare, bare.contains("name"));

        Set<String> members = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script>\n<script>name.|</script>"));
        assertTrue("name. should suggest String.toUpperCase, got: " + members, members.contains("toUpperCase"));
        assertTrue("name. should suggest String.trim, got: " + members, members.contains("trim"));
        assertTrue("name. should suggest String.slice, got: " + members, members.contains("slice"));
        assertTrue("name. should suggest String.length, got: " + members, members.contains("length"));
        assertTrue("name. should suggest String.split, got: " + members, members.contains("split"));
    }

    @Test
    public void richCrossScriptTypesResolveFromLinkedAppJs() throws IOException {
        writeFile("app.js",
                "const username = \"Adeel\";\n"
                        + "const count = 42;\n"
                        + "const items = [1, 2, 3];\n"
                        + "const config = { port: 3000, nested: { ok: true } };\n"
                        + "class ApiClient { fetchData() {} }\n"
                        + "const client = new ApiClient();\n"
                        + "function getUser() { return { id: 1, role: \"admin\" }; }\n"
                        + "const btn = document.getElementById(\"go\");\n"
                        + "/** @typedef {{ id: number }} User */\n");
        File htmlFile = writeFile("index.html", "<button id=\"go\">Go</button>");

        Set<String> userStr = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script><script>username.|</script>"));
        assertTrue("username. should suggest toUpperCase, got: " + userStr, userStr.contains("toUpperCase"));

        Set<String> num = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script><script>count.|</script>"));
        assertTrue("count. should suggest toFixed, got: " + num, num.contains("toFixed"));

        Set<String> arr = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script><script>items.|</script>"));
        assertTrue("items. should suggest map, got: " + arr, arr.contains("map"));
        assertTrue("items. should suggest filter, got: " + arr, arr.contains("filter"));
        assertTrue("items. should suggest push, got: " + arr, arr.contains("push"));
        assertTrue("items. should suggest length, got: " + arr, arr.contains("length"));

        Set<String> cfg = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script><script>config.|</script>"));
        assertTrue("config. should suggest port, got: " + cfg, cfg.contains("port"));
        assertTrue("config. should suggest nested, got: " + cfg, cfg.contains("nested"));

        Set<String> nested = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script><script>config.nested.|</script>"));
        assertTrue("config.nested. should suggest ok, got: " + nested, nested.contains("ok"));

        Set<String> port = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script><script>config.port.|</script>"));
        assertTrue("config.port. should suggest toFixed, got: " + port, port.contains("toFixed"));

        Set<String> clientMembers = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script><script>client.|</script>"));
        assertTrue("client. should suggest fetchData, got: " + clientMembers, clientMembers.contains("fetchData"));

        Set<String> retMembers = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script><script>getUser().|</script>"));
        assertTrue("getUser(). should suggest id, got: " + retMembers, retMembers.contains("id"));
        assertTrue("getUser(). should suggest role, got: " + retMembers, retMembers.contains("role"));

        Set<String> btnMembers = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script><script>btn.|</script>"));
        assertTrue("btn. should suggest classList, got: " + btnMembers, btnMembers.contains("classList"));

        Set<String> btnAdd = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script><script>btn.add|</script>"));
        assertTrue("btn.add should suggest addEventListener, got: " + btnAdd, btnAdd.contains("addEventListener"));
    }

    @Test
    public void multiFileChainingQueryStringsAndCdnSkip() throws IOException {
        writeFile("a.js", "class Repo { load() {} }\n");
        writeFile("b.js", "const repo = new Repo();\n");
        writeFile("js/app.js", "const cfg = { mode: \"prod\" };\n");
        File htmlFile = writeFile("index.html", "");

        Set<String> repoMembers = labels(completeAtMarker(htmlFile,
                "<script src=\"https://cdn.example.com/lib.js\"></script>\n"
                        + "<script src=\"a.js\"></script>\n"
                        + "<script src=\"b.js\"></script>\n"
                        + "<script>repo.|</script>"));
        assertTrue("repo. should resolve class Repo declared in a.js, got: " + repoMembers, repoMembers.contains("load"));

        Set<String> queryMembers = labels(completeAtMarker(htmlFile,
                "<script src=\"./js/app.js?v=2\"></script>\n"
                        + "<script>cfg.|</script>"));
        assertTrue("Query-suffixed relative script should resolve cfg.mode, got: " + queryMembers, queryMembers.contains("mode"));
    }

    @Test
    public void unsavedLiveBufferUpdateInvalidatesCachesImmediately() throws IOException {
        File appFile = writeFile("app.js", "const a = 1;\n");
        File htmlFile = writeFile("index.html", "");

        // Prime caches with disk content first.
        Set<String> initial = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script><script>liveUser.|</script>"));
        assertFalse("Disk version does not declare liveUser", initial.contains("email"));

        // Update app.js in the live overlay ONLY (do not write to disk).
        index.updateDocumentSnapshot(
                appFile.getAbsolutePath(),
                "const liveUser = { email: \"a@b.com\" };\n",
                "javascript");
        try {
            Set<String> updated = labels(completeAtMarker(htmlFile,
                    "<script src=\"app.js\"></script><script>liveUser.|</script>"));
            assertTrue("Live unsaved edit in app.js must immediately resolve liveUser.email, got: " + updated,
                    updated.contains("email"));
        } finally {
            index.closeDocument(appFile.getAbsolutePath());
        }
    }

    @Test
    public void unclosedBraceInFirstInlineScriptDoesNotBreakSecondInlineScript() throws IOException {
        File htmlFile = writeFile("index.html", "");
        Set<String> members = labels(completeAtMarker(htmlFile,
                "<script>if (true) {</script>\n<script>const msg = \"hi\"; msg.|</script>"));
        assertTrue("Second inline script should still resolve String.toUpperCase, got: " + members,
                members.contains("toUpperCase"));
        assertTrue("Second inline script should still resolve String.trim, got: " + members,
                members.contains("trim"));
    }

    @Test
    public void classicAndModuleScriptsRemainStrictlyIsolated() throws IOException {
        writeFile("mod.js", "const secret = \"x\";\n");
        writeFile("app.js", "const globalVal = \"x\";\n");
        File htmlFile = writeFile("index.html", "");

        Set<String> classicBare = labels(completeAtMarker(htmlFile,
                "<script type=\"module\" src=\"mod.js\"></script>\n<script>sec|</script>"));
        assertFalse("Classic inline script must not see module script binding 'secret'",
                classicBare.contains("secret"));

        Set<String> classicMembers = labels(completeAtMarker(htmlFile,
                "<script type=\"module\" src=\"mod.js\"></script>\n<script>secret.|</script>"));
        assertTrue("Classic inline script must not resolve members of module binding 'secret', got: " + classicMembers,
                classicMembers.isEmpty());

        Set<String> moduleBare = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script>\n<script type=\"module\">glob|</script>"));
        assertFalse("Module inline script must not be polluted with classic global 'globalVal'",
                moduleBare.contains("globalVal"));
    }

    @Test
    public void linkedUserBindingShadowsBuiltinDocumentGlobal() throws IOException {
        writeFile("app.js", "const document = { customProp: 123 };\n");
        File htmlFile = writeFile("index.html", "");

        Set<String> members = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script><script>document.|</script>"));
        assertTrue("User 'document' from app.js must shadow built-in DOM document, got: " + members,
                members.contains("customProp"));
        assertFalse("Built-in getElementById should be shadowed by user 'document'",
                members.contains("getElementById"));
    }

    @Test
    public void inlineEventAttributeResolvesLinkedScriptMembers() throws IOException {
        writeFile("app.js", "const user = { save() {}, name: \"Adeel\" };\n");
        File htmlFile = writeFile("index.html", "");

        Set<String> members = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script>\n<button onclick=\"user.|\">Save</button>"));
        assertTrue("onclick=\"user.\" should suggest save, got: " + members, members.contains("save"));
        assertTrue("onclick=\"user.\" should suggest name, got: " + members, members.contains("name"));
    }

    @Test
    public void embeddedTypeScriptScriptResolvesLinkedClassicTsTypes() throws IOException {
        writeFile("types.ts",
                "interface Profile { handle: string; }\n"
                        + "const p: Profile = { handle: \"a\" };\n");
        File htmlFile = writeFile("index.html", "");

        Set<String> members = labels(completeAtMarker(htmlFile,
                "<script lang=\"ts\" src=\"types.ts\"></script>\n"
                        + "<script lang=\"ts\">p.|</script>"));
        assertTrue("Embedded <script lang=\"ts\"> should resolve p.handle from types.ts, got: " + members,
                members.contains("handle"));
    }

    @Test
    public void crossScriptJsDocTypedefAndSymbolLinksRespectModuleIsolation() throws IOException {
        writeFile("app.js",
                "/** @typedef {{ id: number, name: string }} User */\n"
                        + "class ApiService {\n"
                        + "  fetch() {}\n"
                        + "}\n");
        writeFile("mod.js",
                "/** @typedef {{ secret: string }} SecretType */\n");
        File htmlFile = writeFile("index.html", "");

        Set<String> paramUser = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script>\n"
                        + "<script>\n"
                        + "/** @param {Us| */\n"
                        + "</script>"));
        assertTrue("Cross-script JSDoc @param {Us should suggest User, got: " + paramUser,
                paramUser.contains("User"));

        Set<String> paramApi = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script>\n"
                        + "<script>\n"
                        + "/** @param {Api| */\n"
                        + "</script>"));
        assertTrue("Cross-script JSDoc @param {Api should suggest ApiService, got: " + paramApi,
                paramApi.contains("ApiService"));

        Set<String> linkApi = labels(completeAtMarker(htmlFile,
                "<script src=\"app.js\"></script>\n"
                        + "<script>\n"
                        + "/** {@link Api| */\n"
                        + "</script>"));
        assertTrue("Cross-script JSDoc {@link Api should suggest ApiService, got: " + linkApi,
                linkApi.contains("ApiService"));

        Set<String> moduleLeak = labels(completeAtMarker(htmlFile,
                "<script type=\"module\" src=\"mod.js\"></script>\n"
                        + "<script>\n"
                        + "/** @param {Sec| */\n"
                        + "</script>"));
        assertFalse("Module @typedef SecretType must not leak into classic inline JSDoc",
                moduleLeak.contains("SecretType"));
    }
}
