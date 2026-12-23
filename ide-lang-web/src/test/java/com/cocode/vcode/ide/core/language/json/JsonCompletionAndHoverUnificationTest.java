package com.cocode.vcode.ide.core.language.json;

import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.hover.JsonHoverProvider;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.InsertTextFormat;
import com.cocode.vcode.ide.core.lsp.servers.JsonLspServer;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end pure-JVM checks across JsonAutoCompleteEngine, JsonHoverProvider, and JsonLspServer
 * verifying nested/array completions, quote hygiene, deprecated ranking, and unified hover docs.
 */
public class JsonCompletionAndHoverUnificationTest {

    private JsonAutoCompleteEngine engine;
    private JsonHoverProvider hoverProvider;
    private JsonLspServer lspServer;

    @Before
    public void setUp() {
        StaticCompletionLoader.resetForTest();
        engine = new JsonAutoCompleteEngine();
        hoverProvider = new JsonHoverProvider();
        lspServer = new JsonLspServer();
    }

    @After
    public void tearDown() {
        StaticCompletionLoader.resetForTest();
    }

    @Test
    public void packageJsonNestedObjectsAndEnumsWork() {
        File pkg = new File("/proj/package.json");

        Set<String> scripts = labelSet(complete(pkg, "{\n  \"scripts\": {\n    \"\"\n  }\n}", "\"\"\n  }"));
        assertContainsAll(scripts, "dev", "build", "test", "lint", "prepare");

        Set<String> exports = labelSet(complete(pkg, "{\n  \"exports\": {\n    \"\"\n  }\n}", "\"\"\n  }"));
        assertContainsAll(exports, "import", "require", "types", "default");

        Set<String> engines = labelSet(complete(pkg, "{\n  \"engines\": {\n    \"\"\n  }\n}", "\"\"\n  }"));
        assertContainsAll(engines, "node", "npm");

        Map<String, CompletionItem> accessItems = byLabel(complete(
                pkg, "{\n  \"publishConfig\": {\n    \"access\": \"\"\n  }\n}", "\"\"\n  }"));
        assertTrue(accessItems.containsKey("public"));
        assertTrue(accessItems.containsKey("restricted"));
        assertTrue("enumDescriptions must populate documentation",
                accessItems.get("public").getDocumentation().toLowerCase().contains("publicly"));
    }

    @Test
    public void tsconfigAndJsconfigShareParity() {
        for (String name : new String[]{"/proj/tsconfig.json", "/proj/jsconfig.json"}) {
            File file = new File(name);

            Set<String> optKeys = labelSet(complete(file, "{\n  \"compilerOptions\": {\n    \"\"\n  }\n}", "\"\"\n  }"));
            assertContainsAll(optKeys, "noUncheckedIndexedAccess", "verbatimModuleSyntax",
                    "erasableSyntaxOnly", "moduleDetection");

            Set<String> targets = labelSet(complete(file, "{\n  \"compilerOptions\": {\n    \"target\": \"\"\n  }\n}", "\"\"\n  }"));
            assertContainsAll(targets, "ES2024", "ESNext");

            Set<String> modules = labelSet(complete(file, "{\n  \"compilerOptions\": {\n    \"module\": \"\"\n  }\n}", "\"\"\n  }"));
            assertContainsAll(modules, "NodeNext", "Preserve");

            Set<String> resolutions = labelSet(complete(file, "{\n  \"compilerOptions\": {\n    \"moduleResolution\": \"\"\n  }\n}", "\"\"\n  }"));
            assertContainsAll(resolutions, "bundler", "nodenext");

            Map<String, CompletionItem> libs = byLabel(complete(file,
                    "{\n  \"compilerOptions\": {\n    \"lib\": [\"\"]\n  }\n}", "\"\"]"));
            assertTrue(name + " lib must suggest DOM", libs.containsKey("DOM"));
            assertTrue(name + " lib must suggest ES2022", libs.containsKey("ES2022"));
            assertFalse(name + " lib item must carry documentation", libs.get("DOM").getDocumentation().isEmpty());
        }
    }

    @Test
    public void manifestWebmanifestArrayObjectsAndEnumsWork() {
        File manifest = new File("/proj/manifest.webmanifest");

        Map<String, CompletionItem> displayItems = byLabel(complete(
                manifest, "{\n  \"display\": \"\"\n}", "\"\"\n}"));
        assertTrue(displayItems.containsKey("standalone"));
        assertTrue(displayItems.containsKey("fullscreen"));
        assertTrue(displayItems.get("standalone").getDocumentation().toLowerCase().contains("chrome"));

        Set<String> iconKeys = labelSet(complete(
                manifest, "{\n  \"icons\": [{ \"\" }]\n}", "\"\" }"));
        assertContainsAll(iconKeys, "src", "sizes", "type", "purpose");

        Map<String, CompletionItem> purposeItems = byLabel(complete(
                manifest, "{\n  \"icons\": [{ \"purpose\": \"\" }]\n}", "\"\" }"));
        assertContainsAll(purposeItems.keySet(), "any", "maskable", "monochrome");
        assertTrue(purposeItems.get("maskable").getDocumentation().toLowerCase().contains("safe padding"));
    }

    @Test
    public void formatterRcAndPrettierOverridesWork() {
        for (String name : new String[]{"/proj/.prettierrc", "/proj/.formatterrc.json"}) {
            File file = new File(name);
            Set<String> rootKeys = labelSet(complete(file, "{\n  \"\"\n}", "\"\"\n}"));
            assertContainsAll(rootKeys, "printWidth", "trailingComma", "endOfLine");

            Map<String, CompletionItem> tcItems = byLabel(complete(file, "{\n  \"trailingComma\": \"\"\n}", "\"\"\n}"));
            assertContainsAll(tcItems.keySet(), "all", "es5", "none");
            assertTrue(tcItems.get("es5").getDocumentation().toLowerCase().contains("es5"));

            Set<String> overrideOpts = labelSet(complete(
                    file, "{\n  \"overrides\": [{ \"options\": { \"\" } }]\n}", "\"\" } }"));
            assertContainsAll(overrideOpts, "printWidth", "singleQuote", "endOfLine");
        }
    }

    @Test
    public void vcodeSettingsCompletionsWorkAcrossAllSections() {
        File settings = new File("VCodeProjects/settings.json");

        Set<String> root = labelSet(complete(settings, "{\n  \"\"\n}", "\"\"\n}"));
        assertContainsAll(root, "editor", "appearance", "git", "general", "formatter");

        Set<String> editor = labelSet(complete(settings, "{\n  \"editor\": {\n    \"\"\n  }\n}", "\"\"\n  }"));
        assertContainsAll(editor, "fontSize", "acceptCompletionOnEnter", "bracketHighlighting");

        Map<String, CompletionItem> theme = byLabel(complete(settings,
                "{\n  \"appearance\": {\n    \"theme\": \"\"\n  }\n}", "\"\"\n  }"));
        assertContainsAll(theme.keySet(), "SYSTEM", "DARK", "LIGHT");
        assertFalse(theme.get("DARK").getDocumentation().isEmpty());

        Set<String> eol = labelSet(complete(settings,
                "{\n  \"formatter\": {\n    \"endOfLine\": \"\"\n  }\n}", "\"\"\n  }"));
        assertContainsAll(eol, "lf", "crlf", "cr", "auto");
    }

    @Test
    public void duplicateKeyExclusionQuoteHygieneAndExistingKeySafety() {
        File pkg = new File("/proj/package.json");

        // Sibling key "name" excluded at root, still allowed inside nested object
        String nestedDoc = "{\n  \"name\": \"app\",\n  \"scripts\": {\n    \"\"\n  }\n}";
        Set<String> rootAfterName = labelSet(complete(pkg, "{\n  \"name\": \"app\",\n  \"\"\n}", "\"\"\n}"));
        assertFalse("Existing key 'name' must be excluded", rootAfterName.contains("name"));
        assertTrue(rootAfterName.contains("version"));
        assertTrue(labelSet(complete(pkg, nestedDoc, "\"\"\n  }")).contains("build"));

        // Auto-close quotes without colon consume trailing quote and emit $0 snippet (never '|')
        String autoQuoteDoc = "{ \"na\" }";
        int cursorNa = autoQuoteDoc.indexOf("na") + 2;
        engine.setCurrentFile(pkg);
        List<CompletionItem> items = engine.getSuggestions(autoQuoteDoc, cursorNa);
        CompletionItem nameItem = byLabel(items).get("name");
        assertNotNull(nameItem);
        assertEquals(1, nameItem.getReplaceAfterLength());
        assertTrue(nameItem.getInsertText().contains("$0"));
        assertFalse(nameItem.getInsertText().contains("|"));

        // Editing an existing key before ':' replaces only key text and does not duplicate ': ""'
        String existingKeyDoc = "{ \"na\": \"app\" }";
        List<CompletionItem> renameItems = engine.getSuggestions(existingKeyDoc, cursorNa);
        CompletionItem renameName = byLabel(renameItems).get("name");
        assertNotNull(renameName);
        assertEquals("name", renameName.getInsertText());
        assertEquals(InsertTextFormat.PLAIN_TEXT, renameName.getInsertTextFormat());
        assertEquals(2, renameName.getReplaceLength());
        assertEquals(0, renameName.getReplaceAfterLength());

        // Enum value inside quotes inserts bare string with replaceAfterLength == 0
        String typeDoc = "{ \"type\": \"\" }";
        int typeCursor = typeDoc.indexOf("\"\"") + 1;
        CompletionItem moduleItem = byLabel(engine.getSuggestions(typeDoc, typeCursor)).get("module");
        assertNotNull(moduleItem);
        assertEquals("module", moduleItem.getInsertText());
        assertEquals(0, moduleItem.getReplaceAfterLength());
    }

    @Test
    public void deprecatedKeysRankBehindActiveKeysAndShowDeprecatedMarker() {
        File pkg = new File("/proj/package.json");
        List<CompletionItem> pkgItems = complete(pkg, "{\n  \"typ\"\n}", "typ\"\n}");
        int typesIdx = indexOfLabel(pkgItems, "types");
        int typingsIdx = indexOfLabel(pkgItems, "typings");
        assertTrue("types must appear in suggestions", typesIdx >= 0);
        assertTrue("typings must appear in suggestions", typingsIdx >= 0);
        assertTrue("types must rank ahead of deprecated typings", typesIdx < typingsIdx);
        assertTrue(pkgItems.get(typingsIdx).getDocumentation().contains("@deprecated"));

        File settings = new File("VCodeProjects/settings.json");
        List<CompletionItem> edItems = complete(settings, "{\n  \"editor\": {\n    \"\"\n  }\n}", "\"\"\n  }");
        int bhIdx = indexOfLabel(edItems, "bracketHighlighting");
        int mbIdx = indexOfLabel(edItems, "matchBrackets");
        assertTrue("bracketHighlighting must appear in suggestions", bhIdx >= 0);
        assertTrue("matchBrackets must appear in suggestions", mbIdx >= 0);
        assertTrue("bracketHighlighting must rank ahead of deprecated matchBrackets", bhIdx < mbIdx);
        assertTrue(edItems.get(mbIdx).getDocumentation().contains("@deprecated"));
    }

    @Test
    public void hoverIsUnifiedAndProducesZeroFalsePositives() {
        // Unknown JSON file returns null from both providers
        String unknown = "{\n  \"name\": \"foo\",\n  \"version\": \"1.0.0\",\n  \"target\": \"ES2022\"\n}";
        assertBothHoverNull("file:///proj/data.json", unknown, "\"name\"");
        assertBothHoverNull("file:///proj/data.json", unknown, "\"version\"");
        assertBothHoverNull("file:///proj/data.json", unknown, "\"target\"");

        // VS Code settings.json returns null
        assertBothHoverNull("file:///proj/settings.json", "{\n  \"editor.fontSize\": 14\n}", "\"editor.fontSize\"");

        // package.json
        String pkg = "{\n  \"name\": \"demo\",\n  \"type\": \"module\",\n  \"typings\": \"index.d.ts\",\n  \"scripts\": {\n    \"build\": \"tsc\"\n  }\n}";
        assertBothHoverContains("file:///proj/package.json", pkg, "\"name\"", "name of the package");
        assertBothHoverContains("file:///proj/package.json", pkg, "\"build\"", "production output");
        assertBothHoverContains("file:///proj/package.json", pkg, "\"module\"", "ECMAScript modules");
        assertBothHoverContains("file:///proj/package.json", pkg, "\"typings\"", "@deprecated");

        // tsconfig.json & jsconfig.json
        String ts = "{\n  \"compilerOptions\": {\n    \"verbatimModuleSyntax\": true,\n    \"moduleResolution\": \"bundler\",\n    \"lib\": [\"ES2022\", \"DOM\"]\n  }\n}";
        for (String uri : new String[]{"file:///proj/tsconfig.json", "file:///proj/jsconfig.json"}) {
            assertBothHoverContains(uri, ts, "\"verbatimModuleSyntax\"", "type modifier");
            assertBothHoverContains(uri, ts, "\"bundler\"", "Modern bundler resolution");
            assertBothHoverContains(uri, ts, "\"DOM\"", "lib");
        }

        // manifest.webmanifest
        String manifest = "{\n  \"display\": \"standalone\",\n  \"icons\": [{ \"purpose\": \"maskable\" }]\n}";
        assertBothHoverContains("file:///proj/manifest.webmanifest", manifest, "\"display\"", "display mode");
        assertBothHoverContains("file:///proj/manifest.webmanifest", manifest, "\"standalone\"", "chrome");
        assertBothHoverContains("file:///proj/manifest.webmanifest", manifest, "\"purpose\"", "mask");
        assertBothHoverContains("file:///proj/manifest.webmanifest", manifest, "\"maskable\"", "safe padding");

        // .eslintrc.json
        String eslint = "{\n  \"extends\": [\"eslint:recommended\"],\n  \"parserOptions\": {\n    \"sourceType\": \"module\"\n  }\n}";
        assertBothHoverContains("file:///proj/.eslintrc.json", eslint, "\"extends\"", "Shareable ESLint");
        assertBothHoverContains("file:///proj/.eslintrc.json", eslint, "\"sourceType\"", "ES modules");

        // .prettierrc
        String prettier = "{\n  \"trailingComma\": \"es5\"\n}";
        assertBothHoverContains("file:///proj/.prettierrc", prettier, "\"trailingComma\"", "trailing commas");
        assertBothHoverContains("file:///proj/.prettierrc", prettier, "\"es5\"", "ES5");

        // VCode settings.json
        String settings = "{\n  \"editor\": {\n    \"fontSize\": 14\n  },\n  \"appearance\": {\n    \"theme\": \"DARK\"\n  },\n  \"formatter\": {\n    \"printWidth\": 100\n  }\n}";
        assertBothHoverContains("file:///sdcard/VCodeProjects/settings.json", settings, "\"fontSize\"", "font size");
        assertBothHoverContains("file:///sdcard/VCodeProjects/settings.json", settings, "\"DARK\"", "dark theme");
        assertBothHoverContains("file:///sdcard/VCodeProjects/settings.json", settings, "\"printWidth\"", "line length");

        // "$schema" URL matching on arbitrary filename
        String custom = "{\n  \"$schema\": \"https://json.schemastore.org/package.json\",\n  \"name\": \"demo\"\n}";
        assertBothHoverContains("file:///proj/my-pkg.json", custom, "\"name\"", "name of the package");
    }

    private List<CompletionItem> complete(File file, String doc, String anchor) {
        int idx = doc.indexOf(anchor);
        assertTrue("Anchor not found in doc: " + anchor, idx >= 0);
        int cursor = idx + anchor.indexOf('"') + 1;
        if (anchor.indexOf('"') < 0) {
            cursor = idx + anchor.length();
        }
        engine.setCurrentFile(file);
        return engine.getSuggestions(doc, cursor);
    }

    private void assertBothHoverNull(String uri, String text, String token) {
        TextSnapshot snap = new TextSnapshot(uri, 1, "json", text);
        int offset = text.indexOf(token) + 2;
        assertNull("JsonHoverProvider must return null for " + token + " in " + uri,
                hoverProvider.provideHover(snap, snap.toPosition(offset), null));
        assertNull("JsonLspServer.hover must return null for " + token + " in " + uri,
                lspServer.hover(snap, snap.toPosition(offset)));
    }

    private void assertBothHoverContains(String uri, String text, String token, String expectedSubstring) {
        TextSnapshot snap = new TextSnapshot(uri, 1, "json", text);
        int offset = text.indexOf(token) + 2;
        Hover h1 = hoverProvider.provideHover(snap, snap.toPosition(offset), null);
        Hover h2 = lspServer.hover(snap, snap.toPosition(offset));
        assertNotNull("JsonHoverProvider must return hover for " + token + " in " + uri, h1);
        assertNotNull("JsonLspServer.hover must return hover for " + token + " in " + uri, h2);
        assertEquals("Hover outputs must match exactly", h1.getMarkdownContent(), h2.getMarkdownContent());
        assertTrue("Expected '" + expectedSubstring + "' in hover markdown: " + h1.getMarkdownContent(),
                h1.getMarkdownContent().toLowerCase().contains(expectedSubstring.toLowerCase()));
    }

    private static Set<String> labelSet(List<CompletionItem> items) {
        Set<String> set = new HashSet<>();
        for (CompletionItem ci : items) {
            set.add(ci.getLabel());
        }
        return set;
    }

    private static Map<String, CompletionItem> byLabel(List<CompletionItem> items) {
        Map<String, CompletionItem> map = new HashMap<>();
        for (CompletionItem ci : items) {
            map.putIfAbsent(ci.getLabel(), ci);
        }
        return map;
    }

    private static int indexOfLabel(List<CompletionItem> items, String label) {
        for (int i = 0; i < items.size(); i++) {
            if (label.equals(items.get(i).getLabel())) {
                return i;
            }
        }
        return -1;
    }

    private static void assertContainsAll(Set<String> actual, String... expected) {
        for (String e : expected) {
            assertTrue("Expected completion '" + e + "' in " + actual, actual.contains(e));
        }
    }
}
