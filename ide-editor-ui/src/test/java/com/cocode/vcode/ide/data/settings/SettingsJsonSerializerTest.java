package com.cocode.vcode.ide.data.settings;

import com.cocode.vcode.ide.data.model.AppSettings;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class SettingsJsonSerializerTest {

    @Test
    public void testSerializeStrict20Fields() throws Exception {
        AppSettings s = new AppSettings();
        s.fontSize = 16;
        s.showLineNumbers = true;
        s.autoCloseBrackets = true;
        s.autoCloseQuotes = false;
        s.autoCloseHtmlTags = true;
        s.wordWrap = true;
        s.autoIndent = false;
        s.rainbowBrackets = true;
        s.bracketHighlighting = false;
        s.enableDiagnostics = false;
        s.showSquigglyLines = false;
        s.deleteMatchingPairs = false;
        s.acceptCompletionOnEnter = true;
        s.forceLargeFileHighlighting = true;

        s.theme = AppSettings.Theme.DARK;

        s.gitDefaultBranch = "main";
        s.gitConfirmHardReset = true;
        s.gitAuthorName = "Dev User";
        s.gitAuthorEmail = "dev@example.com";

        s.openPreviewInApp = true;
        s.autoSave = false;

        JSONObject root = SettingsJsonSerializer.serialize(s);

        // Assert root has strictly the 5 categories and NO $schema or extra properties
        assertFalse("Must not have $schema", root.has("$schema"));
        assertEquals("Must have exactly 5 category sections", 5, root.length());
        assertTrue(root.has("editor"));
        assertTrue(root.has("appearance"));
        assertTrue(root.has("git"));
        assertTrue(root.has("general"));
        assertTrue(root.has("formatter"));

        // Editor: 17 fields (plus optional quickSymbols)
        JSONObject editor = root.getJSONObject("editor");
        assertEquals("Editor must have 17 fields", 17, editor.length());
        assertEquals(16, editor.getInt("fontSize"));
        assertEquals(2, editor.getInt("tabSize"));
        assertTrue(editor.getBoolean("insertSpaces"));
        assertTrue(editor.getBoolean("showLineNumbers"));
        assertTrue(editor.getBoolean("autoCloseBrackets"));
        assertFalse(editor.getBoolean("autoCloseQuotes"));
        assertTrue(editor.getBoolean("autoCloseHtmlTags"));
        assertTrue(editor.getBoolean("wordWrap"));
        assertFalse(editor.getBoolean("autoIndent"));
        assertTrue(editor.getBoolean("rainbowBrackets"));
        assertFalse(editor.getBoolean("bracketHighlighting"));
        assertFalse(editor.getBoolean("enableDiagnostics"));
        assertFalse(editor.getBoolean("showSquigglyLines"));
        assertFalse(editor.getBoolean("deleteMatchingPairs"));
        assertTrue(editor.getBoolean("acceptCompletionOnEnter"));
        assertTrue(editor.getBoolean("forceLargeFileHighlighting"));
        assertTrue(editor.getBoolean("showQuickSymbolBar"));

        // Appearance: 1 field
        JSONObject appearance = root.getJSONObject("appearance");
        assertEquals("Appearance must have 1 field", 1, appearance.length());
        assertEquals("DARK", appearance.getString("theme"));

        // Git: 5 fields
        JSONObject git = root.getJSONObject("git");
        assertEquals("Git must have 5 fields", 5, git.length());
        assertEquals("main", git.getString("defaultBranch"));
        assertTrue(git.getBoolean("confirmHardReset"));
        assertTrue(git.getBoolean("showFileTreeStatus"));
        assertEquals("Dev User", git.getString("authorName"));
        assertEquals("dev@example.com", git.getString("authorEmail"));

        // General: 4 fields
        JSONObject general = root.getJSONObject("general");
        assertEquals("General must have 4 fields", 4, general.length());
        assertTrue(general.getBoolean("openPreviewInApp"));
        assertFalse(general.getBoolean("autoSave"));
        assertEquals(2, general.getInt("autoSaveDelay"));
        assertTrue(general.getBoolean("confirmOnTabClose"));
    }

    @Test
    public void testValidateAndParseHierarchicalJson() {
        String json = "{\n" +
                "  \"editor\": {\n" +
                "    \"fontSize\": 20,\n" +
                "    \"wordWrap\": false,\n" +
                "    \"rainbowBrackets\": false,\n" +
                "    \"bracketHighlighting\": false,\n" +
                "    \"enableDiagnostics\": false,\n" +
                "    \"showSquigglyLines\": false,\n" +
                "    \"deleteMatchingPairs\": false,\n" +
                "    \"acceptCompletionOnEnter\": true,\n" +
                "    \"forceLargeFileHighlighting\": true\n" +
                "  },\n" +
                "  \"appearance\": {\n" +
                "    \"theme\": \"LIGHT\"\n" +
                "  },\n" +
                "  \"git\": {\n" +
                "    \"defaultBranch\": \"master\"\n" +
                "  },\n" +
                "  \"general\": {\n" +
                "    \"autoSave\": true\n" +
                "  }\n" +
                "}";

        SettingsJsonSerializer.ValidationResult result =
                SettingsJsonSerializer.validateAndParse(json, new AppSettings());

        assertTrue(result.isValid);
        assertNotNull(result.settings);
        assertEquals(20, result.settings.fontSize);
        assertFalse(result.settings.wordWrap);
        assertFalse(result.settings.rainbowBrackets);
        assertFalse(result.settings.bracketHighlighting);
        assertFalse(result.settings.enableDiagnostics);
        assertFalse(result.settings.showSquigglyLines);
        assertFalse(result.settings.deleteMatchingPairs);
        assertTrue(result.settings.acceptCompletionOnEnter);
        assertTrue(result.settings.forceLargeFileHighlighting);
        assertEquals(AppSettings.Theme.LIGHT, result.settings.theme);
        assertEquals("master", result.settings.gitDefaultBranch);
        assertTrue(result.settings.autoSave);
    }

    @Test
    public void testValidateAndParseFlatDotNotation() {
        String json = "{\n" +
                "  \"editor.fontSize\": 22,\n" +
                "  \"editor.rainbowBrackets\": false,\n" +
                "  \"editor.bracketHighlighting\": false,\n" +
                "  \"editor.enableDiagnostics\": false,\n" +
                "  \"editor.showSquigglyLines\": false,\n" +
                "  \"editor.deleteMatchingPairs\": false,\n" +
                "  \"editor.acceptCompletionOnEnter\": true,\n" +
                "  \"editor.forceLargeFileHighlighting\": true,\n" +
                "  \"appearance.theme\": \"DARK\",\n" +
                "  \"git.authorName\": \"Test Coder\",\n" +
                "  \"general.openPreviewInApp\": false\n" +
                "}";

        SettingsJsonSerializer.ValidationResult result =
                SettingsJsonSerializer.validateAndParse(json, new AppSettings());

        assertTrue(result.isValid);
        assertNotNull(result.settings);
        assertEquals(22, result.settings.fontSize);
        assertFalse(result.settings.rainbowBrackets);
        assertFalse(result.settings.bracketHighlighting);
        assertFalse(result.settings.enableDiagnostics);
        assertFalse(result.settings.showSquigglyLines);
        assertFalse(result.settings.deleteMatchingPairs);
        assertTrue(result.settings.acceptCompletionOnEnter);
        assertTrue(result.settings.forceLargeFileHighlighting);
        assertEquals(AppSettings.Theme.DARK, result.settings.theme);
        assertEquals("Test Coder", result.settings.gitAuthorName);
        assertFalse(result.settings.openPreviewInApp);
    }

    @Test
    public void testLegacyMatchBracketsFallback() {
        String hierarchical = "{\n" +
                "  \"editor\": {\n" +
                "    \"matchBrackets\": false\n" +
                "  }\n" +
                "}";
        SettingsJsonSerializer.ValidationResult result1 =
                SettingsJsonSerializer.validateAndParse(hierarchical, new AppSettings());
        assertTrue(result1.isValid);
        assertFalse(result1.settings.bracketHighlighting);

        String flat = "{\n" +
                "  \"editor.matchBrackets\": false\n" +
                "}";
        SettingsJsonSerializer.ValidationResult result2 =
                SettingsJsonSerializer.validateAndParse(flat, new AppSettings());
        assertTrue(result2.isValid);
        assertFalse(result2.settings.bracketHighlighting);
    }

    @Test
    public void testValidateAndParseInvalidSyntax() {
        String brokenJson = "{\"editor\": { unclosed json";

        SettingsJsonSerializer.ValidationResult result =
                SettingsJsonSerializer.validateAndParse(brokenJson, new AppSettings());

        assertFalse(result.isValid);
        assertNotNull(result.errorMessage);
        assertTrue(result.errorMessage.contains("valid JSON") || result.errorMessage.contains("JSON"));
    }

    @Test
    public void testValidateAndParseUnrelatedJson() {
        String unrelatedJson = "{\n" +
                "  \"name\": \"my-project\",\n" +
                "  \"version\": \"1.0.0\",\n" +
                "  \"dependencies\": {}\n" +
                "}";

        SettingsJsonSerializer.ValidationResult result =
                SettingsJsonSerializer.validateAndParse(unrelatedJson, new AppSettings());

        assertFalse(result.isValid);
        assertNotNull(result.errorMessage);
        assertTrue(result.errorMessage.contains("recognized VCode settings"));
    }

    @Test
    public void testValidateAndParseEmptyJson() {
        SettingsJsonSerializer.ValidationResult resultEmpty =
                SettingsJsonSerializer.validateAndParse("", new AppSettings());
        assertFalse(resultEmpty.isValid);

        SettingsJsonSerializer.ValidationResult resultEmptyObj =
                SettingsJsonSerializer.validateAndParse("{}", new AppSettings());
        assertFalse(resultEmptyObj.isValid);
    }

    @Test
    public void testValidateAndParseDiagnosticsDisabledForcesSquigglyLinesDisabled() {
        String hierarchicalJson = "{\n" +
                "  \"editor\": {\n" +
                "    \"enableDiagnostics\": false,\n" +
                "    \"showSquigglyLines\": true\n" +
                "  }\n" +
                "}";
        SettingsJsonSerializer.ValidationResult resultHierarchical =
                SettingsJsonSerializer.validateAndParse(hierarchicalJson, new AppSettings());
        assertTrue(resultHierarchical.isValid);
        assertFalse(resultHierarchical.settings.enableDiagnostics);
        assertFalse(resultHierarchical.settings.showSquigglyLines);

        String flatJson = "{\n" +
                "  \"editor.enableDiagnostics\": false,\n" +
                "  \"editor.showSquigglyLines\": true\n" +
                "}";
        SettingsJsonSerializer.ValidationResult resultFlat =
                SettingsJsonSerializer.validateAndParse(flatJson, new AppSettings());
        assertTrue(resultFlat.isValid);
        assertFalse(resultFlat.settings.enableDiagnostics);
        assertFalse(resultFlat.settings.showSquigglyLines);
    }

    @Test
    public void testQuickSymbolsSerializationAndDeserialization() throws Exception {
        AppSettings s = new AppSettings();
        s.showQuickSymbolBar = false;
        s.quickSymbols = java.util.Arrays.asList("Tab", "{", "}", "===", "=>");

        JSONObject root = SettingsJsonSerializer.serialize(s);
        JSONObject editor = root.getJSONObject("editor");
        assertFalse(editor.getBoolean("showQuickSymbolBar"));
        assertTrue(editor.has("quickSymbols"));
        org.json.JSONArray arr = editor.getJSONArray("quickSymbols");
        assertEquals(5, arr.length());
        assertEquals("===", arr.getString(3));

        // Deserialization: Hierarchical
        String hierarchicalJson = root.toString();
        SettingsJsonSerializer.ValidationResult resultHierarchical =
                SettingsJsonSerializer.validateAndParse(hierarchicalJson, new AppSettings());
        assertTrue(resultHierarchical.isValid);
        assertFalse(resultHierarchical.settings.showQuickSymbolBar);
        assertNotNull(resultHierarchical.settings.quickSymbols);
        assertEquals(5, resultHierarchical.settings.quickSymbols.size());
        assertEquals("===", resultHierarchical.settings.quickSymbols.get(3));

        // Deserialization: Flat Dot Notation
        String flatJson = "{\n" +
                "  \"editor.showQuickSymbolBar\": true,\n" +
                "  \"editor.quickSymbols\": [\"(\", \")\", \";\", \"const\"]\n" +
                "}";
        SettingsJsonSerializer.ValidationResult resultFlat =
                SettingsJsonSerializer.validateAndParse(flatJson, new AppSettings());
        assertTrue(resultFlat.isValid);
        assertTrue(resultFlat.settings.showQuickSymbolBar);
        assertNotNull(resultFlat.settings.quickSymbols);
        assertEquals(4, resultFlat.settings.quickSymbols.size());
        assertEquals("const", resultFlat.settings.quickSymbols.get(3));
    }

    @Test
    public void testAppSettingsQuickSymbolsDefaultsAndCustom() {
        AppSettings s = new AppSettings();
        assertFalse(s.acceptCompletionOnEnter);
        assertTrue(s.isShowQuickSymbolBar());
        assertEquals(AppSettings.DEFAULT_QUICK_SYMBOLS, s.getQuickSymbolsList());
        assertEquals(18, s.getQuickSymbolsList().size());

        s.setQuickSymbols(java.util.Arrays.asList("a", "b", "c"));
        assertEquals(3, s.getQuickSymbolsList().size());
        assertEquals("a", s.getQuickSymbolsList().get(0));

        s.setQuickSymbols(null);
        assertEquals(18, s.getQuickSymbolsList().size());
        assertEquals(AppSettings.DEFAULT_QUICK_SYMBOLS, s.getQuickSymbolsList());
    }
}
