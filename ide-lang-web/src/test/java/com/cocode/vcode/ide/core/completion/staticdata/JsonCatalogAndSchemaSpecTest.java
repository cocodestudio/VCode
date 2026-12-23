package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.language.json.JsonSchemaManager;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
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
 * Verifies data/json_schemas.json v2 invariants, JsonSchemaSpec parsing,
 * backward-compatible legacy keys, and JsonSchemaManager matching guardrails.
 */
public class JsonCatalogAndSchemaSpecTest {

    @Before
    public void setUp() {
        StaticCompletionLoader.resetForTest();
    }

    @After
    public void tearDown() {
        StaticCompletionLoader.resetForTest();
    }

    @Test
    public void assetContainsZeroRawPipeCharacters() {
        String raw = StaticAssetReader.readAsset(StaticCompletionLoader.JSON_SCHEMAS_ASSET);
        assertNotNull("data/json_schemas.json must be readable", raw);
        assertFalse("data/json_schemas.json must never contain raw pipe characters", raw.contains("|"));
    }

    @Test
    public void specLoadsAllSchemasAndDefsWithCleanProperties() {
        JsonSchemaSpec spec = StaticCompletionLoader.getJsonSchemaSpec();
        assertNotNull(spec);
        assertFalse("JsonSchemaSpec must not be empty", spec.isEmpty());
        assertEquals(2, spec.version);

        List<String> expectedSchemas = Arrays.asList(
                "package.json",
                "tsconfig.json",
                "jsconfig.json",
                "manifest.json",
                ".eslintrc.json",
                "formatterrc",
                "vcode-settings",
                "babel.config.json",
                "json-schema-draft-07"
        );
        for (String id : expectedSchemas) {
            assertNotNull("Missing schema: " + id, spec.getSchema(id));
        }

        for (String defName : Arrays.asList("packageExports", "tsconfigCompilerOptions", "formatterOptions")) {
            assertTrue("Missing $def: " + defName, spec.definitions.containsKey(defName));
            assertFalse("Empty $def: " + defName, spec.definitions.get(defName).isEmpty());
        }

        for (JsonSchemaSpec.SchemaDefinition schema : spec.schemas.values()) {
            assertPropertiesClean(schema.id, schema.properties);
        }
    }

    @Test
    public void legacySchemaKeysMapDerivesExactFiveKeys() {
        Map<String, List<CompletionItem>> legacy = StaticCompletionLoader.getJsonSchemaKeysMap();
        assertNotNull(legacy);
        Set<String> expected = new HashSet<>(Arrays.asList(
                "package.json",
                "tsconfig.json",
                "tsconfig_compilerOptions",
                ".eslintrc.json",
                "manifest.json"
        ));
        assertEquals(expected, legacy.keySet());
        for (String key : expected) {
            assertFalse("Legacy schema key must not be empty: " + key, legacy.get(key).isEmpty());
        }
    }

    @Test
    public void vcodeSettingsAndFormatterRcCoverAllAuthoritativeKeys() {
        JsonSchemaSpec spec = StaticCompletionLoader.getJsonSchemaSpec();

        JsonSchemaSpec.SchemaDefinition settings = spec.getSchema("vcode-settings");
        assertNotNull(settings);
        assertEquals(new HashSet<>(Arrays.asList("editor", "appearance", "git", "general", "formatter")),
                settings.properties.keySet());

        JsonSchemaSpec.PropertySpec editor = settings.getProperty("editor");
        assertNotNull(editor);
        List<String> expectedEditorKeys = Arrays.asList(
                "fontSize", "tabSize", "insertSpaces", "showLineNumbers", "autoCloseBrackets",
                "autoCloseQuotes", "autoCloseHtmlTags", "wordWrap", "autoIndent", "rainbowBrackets",
                "bracketHighlighting", "matchBrackets", "enableDiagnostics", "showSquigglyLines",
                "deleteMatchingPairs", "acceptCompletionOnEnter", "forceLargeFileHighlighting",
                "showQuickSymbolBar", "quickSymbols"
        );
        for (String key : expectedEditorKeys) {
            assertNotNull("Missing editor setting: " + key, editor.properties.get(key));
        }
        assertTrue("matchBrackets must be marked deprecated", editor.properties.get("matchBrackets").deprecated);
        assertFalse("bracketHighlighting must not be deprecated", editor.properties.get("bracketHighlighting").deprecated);

        JsonSchemaSpec.PropertySpec theme = settings.getProperty("appearance").properties.get("theme");
        assertNotNull(theme);
        assertEquals(Arrays.asList("SYSTEM", "DARK", "LIGHT"), theme.enumValues);

        JsonSchemaSpec.PropertySpec git = settings.getProperty("git");
        for (String key : Arrays.asList("defaultBranch", "confirmHardReset", "showFileTreeStatus", "authorName", "authorEmail")) {
            assertNotNull("Missing git setting: " + key, git.properties.get(key));
        }

        JsonSchemaSpec.PropertySpec general = settings.getProperty("general");
        for (String key : Arrays.asList("openPreviewInApp", "autoSave", "autoSaveDelay", "confirmOnTabClose")) {
            assertNotNull("Missing general setting: " + key, general.properties.get(key));
        }

        List<String> expectedFormatterKeys = Arrays.asList(
                "printWidth", "tabWidth", "useTabs", "semi", "singleQuote", "quoteProps",
                "jsxSingleQuote", "trailingComma", "bracketSpacing", "bracketSameLine",
                "arrowParens", "rangeStart", "rangeEnd", "parser", "filepath", "requirePragma",
                "insertPragma", "proseWrap", "htmlWhitespaceSensitivity", "vueIndentScriptAndStyle",
                "endOfLine", "embeddedLanguageFormatting", "singleAttributePerLine"
        );

        JsonSchemaSpec.PropertySpec formatterSection = settings.getProperty("formatter");
        assertNotNull(formatterSection.properties.get("formatOnSave"));
        for (String key : expectedFormatterKeys) {
            assertNotNull("Missing settings.formatter key: " + key, formatterSection.properties.get(key));
        }

        JsonSchemaSpec.SchemaDefinition formatterRc = spec.getSchema("formatterrc");
        assertNotNull(formatterRc);
        for (String key : expectedFormatterKeys) {
            assertNotNull("Missing formatterrc key: " + key, formatterRc.getProperty(key));
        }
        assertNotNull(formatterRc.getProperty("overrides").items);
        assertNotNull(formatterRc.getProperty("overrides").items.properties.get("options"));
        assertFalse(formatterRc.getProperty("overrides").items.properties.get("options").properties.isEmpty());
        for (String lang : Arrays.asList("javascript", "typescript", "html", "css", "json", "markdown")) {
            assertNotNull("Missing per-language formatter block: " + lang, formatterRc.getProperty(lang));
            assertFalse(formatterRc.getProperty(lang).properties.isEmpty());
        }
    }

    @Test
    public void resolveSchemaMatchesFilenamesCaseInsensitivelyAndRespectsGuards() {
        assertSchemaId("package.json", "package.json", null);
        assertSchemaId("package.json", "Package.JSON", null);
        assertSchemaId("tsconfig.json", "tsconfig.json", null);
        assertSchemaId("tsconfig.json", "tsconfig.app.json", null);
        assertSchemaId("jsconfig.json", "jsconfig.json", null);
        assertSchemaId("manifest.json", "manifest.json", null);
        assertSchemaId("manifest.json", "manifest.webmanifest", null);
        assertSchemaId("manifest.json", "app.webmanifest", null);
        assertSchemaId(".eslintrc.json", ".eslintrc", null);
        assertSchemaId(".eslintrc.json", ".eslintrc.json", null);
        assertSchemaId("formatterrc", ".prettierrc", null);
        assertSchemaId("formatterrc", ".prettierrc.json", null);
        assertSchemaId("formatterrc", ".formatterrc.json", null);
        assertSchemaId("babel.config.json", ".babelrc", null);
        assertSchemaId("babel.config.json", "babel.config.json", null);
        assertSchemaId("json-schema-draft-07", "custom.schema.json", null);

        // "$schema" URL overrides filename
        assertSchemaId("package.json", "custom.json",
                "{\n  \"$schema\": \"https://json.schemastore.org/package.json\"\n}");

        // Commented-out or nested "$schema" must not trigger a false match
        assertNull(JsonSchemaManager.resolveSchema("custom.json",
                "{\n  // \"$schema\": \"https://json.schemastore.org/package.json\"\n  \"a\": 1\n}"));
        assertNull(JsonSchemaManager.resolveSchema("custom.json",
                "{\n  \"nested\": { \"$schema\": \"https://json.schemastore.org/package.json\" }\n}"));

        // VCode settings.json positive cases
        assertSchemaId("vcode-settings", "/sdcard/VCodeProjects/settings.json", "{}");
        assertSchemaId("vcode-settings", "C:\\dev\\VCodeProjects\\settings.json", "{}");
        assertSchemaId("vcode-settings", "/proj/.vcode/settings.json", "{}");
        assertSchemaId("vcode-settings", "VCodeProjects/settings.json", "{}");
        assertSchemaId("vcode-settings", "settings.json", "{\n  \"editor\": { \"fontSize\": 14 }\n}");

        // VCode settings.json negative cases (VS Code dot notation & unrelated config)
        assertNull(JsonSchemaManager.resolveSchema("settings.json", "{\n  \"editor.fontSize\": 14\n}"));
        assertNull(JsonSchemaManager.resolveSchema("settings.json", "{\n  \"apiKey\": \"123\"\n}"));

        // Unknown file returns null
        assertNull(JsonSchemaManager.resolveSchema("data.json", "{\n  \"name\": \"foo\"\n}"));
    }

    private static void assertSchemaId(String expectedId, String path, String content) {
        JsonSchemaSpec.SchemaDefinition schema = JsonSchemaManager.resolveSchema(path, content);
        assertNotNull("Expected schema '" + expectedId + "' for " + path, schema);
        assertEquals(expectedId, schema.id);
    }

    private static void assertPropertiesClean(String path, Map<String, JsonSchemaSpec.PropertySpec> props) {
        for (JsonSchemaSpec.PropertySpec prop : props.values()) {
            String fullPath = path + "." + prop.name;
            assertTrue("Description too short (<10 chars) on " + fullPath + ": " + prop.description,
                    prop.description.trim().length() >= 10);
            Set<String> seenEnums = new HashSet<>();
            for (String ev : prop.enumValues) {
                assertTrue("Duplicate enum '" + ev + "' on " + fullPath, seenEnums.add(ev));
            }
            if (!prop.properties.isEmpty()) {
                assertPropertiesClean(fullPath, prop.properties);
            }
            if (prop.items != null) {
                Set<String> seenItemEnums = new HashSet<>();
                for (String ev : prop.items.enumValues) {
                    assertTrue("Duplicate item enum '" + ev + "' on " + fullPath + "[]", seenItemEnums.add(ev));
                }
                if (!prop.items.properties.isEmpty()) {
                    assertPropertiesClean(fullPath + "[]", prop.items.properties);
                }
            }
        }
    }
}
