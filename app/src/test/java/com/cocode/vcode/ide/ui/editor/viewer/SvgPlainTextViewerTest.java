package com.cocode.vcode.ide.ui.editor.viewer;

import android.content.Context;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.language.api.LanguageDescriptor;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.views.CodeEditText;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.IOException;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying that SVG files are opened as plain text without syntax highlighting
 * or autocomplete engines, while preserving visual web preview capabilities.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class SvgPlainTextViewerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        context.setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight);
    }

    @Test
    public void testSvgHasNoLanguageServerOrSyntaxHighlighter() {
        LanguageHub hub = LanguageHub.getInstance();
        assertFalse("SVG must not expose an active LSP server", hub.hasLspServer("svg"));

        LanguagePlugin plugin = hub.getPluginForFileType(FileType.SVG);
        assertNotNull("SVG metadata plugin must be registered", plugin);
        assertNull("SVG must not provide a SyntaxHighlighter", plugin.createHighlighter(context));
        assertNull("SVG must not provide an AutoCompleteEngine", plugin.createAutoCompleteEngine(context));

        LanguageDescriptor def = hub.getDescriptorForExtension("svg");
        assertNotNull("SVG language descriptor must be registered for file tree presentation", def);
        assertEquals("SVG", def.getDisplayName());
    }

    @Test
    public void testCodeEditTextHasNoSyntaxHighlighterForSvg() {
        CodeEditText editor = new CodeEditText(context);
        editor.setFileType(FileType.SVG);

        assertNull("CodeEditText must have null SyntaxHighlighter for SVG files", editor.getSyntaxHighlighter());
    }

    @Test
    public void testAutoCompleteEngineHasNoSpecialTriggersForSvg() {
        String triggers = AutoCompleteEngine.getTriggerCharacters(FileType.SVG);
        assertEquals("SVG must fall back to default trigger characters without tag/attribute triggers", ".", triggers);
    }

    @Test
    public void testViewerManagerReturnsCodeViewerInTextModeAndWebPreviewInPreviewMode() throws IOException {
        File svgFile = tempFolder.newFile("sample.svg");
        EditorFile editorFile = new EditorFile("sample_svg_1", svgFile, "<svg viewBox=\"0 0 100 100\"><circle cx=\"50\" cy=\"50\" r=\"40\"/></svg>", FileType.SVG);

        assertEquals(FileType.SVG, editorFile.getFileType());
        assertFalse("SVG files must be text-based", editorFile.isBinaryAsset());

        ViewerManager vm = new ViewerManager();
        IFileViewer textViewer = vm.getOrCreateViewer(context, editorFile, false);
        assertTrue("Text mode for SVG must resolve to CodeFileViewer", textViewer instanceof CodeFileViewer);

        IFileViewer previewViewer = vm.getOrCreateViewer(context, editorFile, true);
        assertTrue("Preview mode for SVG must resolve to WebPreviewViewer", previewViewer instanceof WebPreviewViewer);
    }

    @Test
    public void testJsonSchemasAssetLocationAndLoading() {
        assertEquals("data/json_schemas.json", StaticCompletionLoader.JSON_SCHEMAS_ASSET);

        Map<String, ?> schemas = StaticCompletionLoader.getJsonSchemaKeysMap();
        assertNotNull("JSON schemas must load successfully from data/json_schemas.json", schemas);
        assertFalse("JSON schema keys must not be empty", schemas.isEmpty());
    }
}

