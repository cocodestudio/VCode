package com.cocode.vcode.ide.core.lsp.presentation;

import com.cocode.vcode.ide.core.autocomplete.PathAutoCompleteEngine;
import com.cocode.vcode.ide.core.autocomplete.types.TypeDefinitionIndexer;
import com.cocode.vcode.ide.core.platform.WorkspaceStoragePaths;
import com.cocode.vcode.ide.core.completion.staticdata.StaticAssetReader;
import com.cocode.vcode.ide.core.language.api.CompletionRanker;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.SymbolKey;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemLabelDetails;
import com.cocode.vcode.ide.core.platform.AssetProvider;
import com.cocode.vcode.ide.utils.ColorParser;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM verification tests for declarative completion presentation loading,
 * normalization across all 5 categories, duplicate suppression, and length capping.
 */
public class CompletionPresentationTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void loadsDeclarativeConfigFromAssets() {
        CompletionPresentationConfig.reloadForTest();
        CompletionPresentationConfig cfg = CompletionPresentationConfig.getInstance();

        assertEquals(20, cfg.getMaxInlineDetailChars());
        assertEquals(28, cfg.getMaxDescriptionChars());
        assertEquals("+ ", cfg.getAutoImportPrefix());
        assertTrue(cfg.isSuppressWhenEqualsLabel());

        assertEquals("tag", cfg.getKindLabel("html.tag"));
        assertEquals("close", cfg.getKindLabel("html.closeTag"));
        assertEquals("property", cfg.getKindLabel("css.property"));
        assertEquals("keyword", cfg.getKindLabel("js.keyword"));
        assertEquals("local", cfg.getKindLabel("js.local"));
        assertEquals("npm", cfg.getKindLabel("npm.package"));
        assertEquals("folder", cfg.getKindLabel("path.folder"));
    }

    @Test
    public void suppressesDescriptionAndInlineWhenEqualToLabel() {
        CompletionItem attrVal = new CompletionItem("false", "false", "", CompletionItem.Type.VALUE, 0);
        CompletionPresentationNormalizer.applyOrigin(attrVal, "false", "FALSE");

        assertNotNull(attrVal.getLabelDetails());
        assertEquals("", attrVal.getLabelDetails().detail);
        assertEquals("", attrVal.getLabelDetails().description);
        assertEquals("", attrVal.getDetail());
    }

    @Test
    public void truncatesOverlongInlineSignaturesAndPathDescriptions() {
        CompletionItem item = new CompletionItem("debounce", "debounce(|)", "", CompletionItem.Type.FUNCTION, 0);
        String inline = CompletionPresentationNormalizer.extractInlineParams(
                "debounce(callback, waitMilliseconds, optionsObject): DebouncedFn", "debounce");
        CompletionPresentationNormalizer.applyAutoImport(item, inline,
                "packages/frontend/src/utils/timing/debounce.js");

        CompletionItemLabelDetails details = item.getLabelDetails();
        assertNotNull(details);
        assertTrue(details.detail.length() <= 20);
        assertTrue(details.detail.endsWith("\u2026"));
        assertTrue(details.description.startsWith("+ "));
        assertTrue(details.description.length() <= 28);
        assertTrue(details.description.contains("debounce.js"));
    }

    @Test
    public void normalizesCssVariableWithColorSwatchAcrossIndexEntries() {
        IndexSymbolEntry varEntry = new IndexSymbolEntry(
                SymbolKey.cssVar("--accent-color"),
                "--accent-color",
                IndexSymbolEntry.KIND_CSS_VARIABLE,
                IndexSymbolEntry.FLAG_NONE,
                1,
                3,
                "#FF5733");
        CompletionItem item = varEntry.toCompletionItem("styles/theme.css");

        assertNotNull(item.getLabelDetails());
        assertEquals("#FF5733", item.getLabelDetails().description);
        assertEquals(ColorParser.parse("#FF5733").intValue(), item.getCustomColor());
        assertNotEquals(0, item.getCustomColor());
    }

    @Test
    public void normalizesCrossFileExportFromIndexWithCompactPathOrigin() {
        IndexSymbolEntry exportEntry = new IndexSymbolEntry(
                SymbolKey.jsExport("src/utils/format.js", "formatDate"),
                "formatDate",
                IndexSymbolEntry.KIND_JS_EXPORT,
                IndexSymbolEntry.FLAG_EXPORTED,
                2,
                10,
                "(date, locale)||string");
        CompletionItem item = exportEntry.toCompletionItem("src/utils/format.js");

        assertNotNull(item.getLabelDetails());
        assertEquals("(date, locale)", item.getLabelDetails().detail);
        assertEquals("src/utils/format.js", item.getLabelDetails().description);
        assertEquals("src/utils/format.js", item.getDetail());
    }

    @Test
    public void excludesNormalizedWordEchoWhenSemanticSymbolExists() {
        CompletionItem fn = CompletionPresentationNormalizer.applyKind(
                new CompletionItem("render", "render", "", CompletionItem.Type.FUNCTION, 0), "js.function");
        CompletionItem word = CompletionPresentationNormalizer.applyKind(
                new CompletionItem("render", "render", "", CompletionItem.Type.VALUE, 0), "js.word");

        List<CompletionItem> ranked = CompletionRanker.filterAndRank(Arrays.asList(word, fn), "render");
        assertEquals(1, ranked.size());
        assertEquals("fn", ranked.get(0).getDetail());
    }

    @Test
    public void pathEngineEmitsCanonicalFolderAndCompactParentLabels() throws Exception {
        File root = tempFolder.getRoot();
        File nested = new File(root, "src/components");
        assertTrue(nested.mkdirs());
        File helper = new File(nested, "Button.tsx");
        Files.write(helper.toPath(), "export const Button = () => null;\n".getBytes(StandardCharsets.UTF_8));
        File entry = new File(root, "index.ts");
        Files.write(entry.toPath(), "".getBytes(StandardCharsets.UTF_8));

        PathAutoCompleteEngine engine = new PathAutoCompleteEngine();
        engine.setCurrentFile(entry);
        engine.setWorkspaceRoot(root);
        List<CompletionItem> rootItems = engine.getSuggestionsForPath("./");

        CompletionItem folderItem = rootItems.stream()
                .filter(i -> "src/".equals(i.getLabel()))
                .findFirst()
                .orElse(null);
        assertNotNull(folderItem);
        assertNotNull(folderItem.getLabelDetails());
        assertEquals("folder", folderItem.getLabelDetails().description);
        assertEquals("folder", folderItem.getDetail());

        List<CompletionItem> recursiveItems = engine.getSuggestionsForPath("Button");
        CompletionItem fileItem = recursiveItems.stream()
                .filter(i -> "Button.tsx".equals(i.getLabel()))
                .findFirst()
                .orElse(null);
        assertNotNull(fileItem);
        assertNotNull(fileItem.getLabelDetails());
        assertEquals("src/components", fileItem.getLabelDetails().description);
    }

    @Test
    public void configDoesNotPermanentlyPinDefaultsBeforeAssetProviderRegisters() {
        StaticAssetReader.resetForTest();
        CompletionPresentationConfig.resetForTest();
        try {
            // Simulate early access while no real asset is loaded (prior to AssetProvider registration)
            StaticAssetReader.setAssetOverride(CompletionPresentationConfig.ASSET_PATH, "");
            CompletionPresentationConfig initial = CompletionPresentationConfig.getInstance();
            assertEquals("tag", initial.getKindLabel("html.tag"));

            // Now bind a real AssetProvider (simulating IdeAppGraph startup) and clear empty override
            StaticAssetReader.setAssetOverride(CompletionPresentationConfig.ASSET_PATH, null);
            StaticAssetReader.setAssetProvider(new AssetProvider() {
                @Override
                public InputStream open(String assetPath) {
                    return new ByteArrayInputStream(
                            ("{\"version\":1,\"limits\":{\"maxInlineDetailChars\":16,\"maxDescriptionChars\":24},"
                                    + "\"kindLabels\":{\"html.tag\":\"custom-tag\"},\"autoImportPrefix\":\"+ \",\"suppressWhenEqualsLabel\":true}")
                                    .getBytes(StandardCharsets.UTF_8));
                }

                @Override
                public boolean exists(String assetPath) {
                    return CompletionPresentationConfig.ASSET_PATH.equals(assetPath);
                }
            });

            CompletionPresentationConfig reloaded = CompletionPresentationConfig.getInstance();
            assertTrue(reloaded.isLoadedFromAsset());
            assertEquals("custom-tag", reloaded.getKindLabel("html.tag"));
            assertEquals(16, reloaded.getMaxInlineDetailChars());
        } finally {
            StaticAssetReader.resetForTest();
            CompletionPresentationConfig.resetForTest();
        }
    }

    @Test
    public void stalePrePhase2DepsCacheIsRejectedCleanlyWithoutCrashing() throws Exception {
        File root = tempFolder.getRoot();
        File cacheFile = WorkspaceStoragePaths.depsSymbolsFile(root);
        assertTrue(cacheFile.getParentFile().mkdirs());
        // Pre-Phase-2 v1 cache without __formatVersion header
        String legacyCache = "{\"lodash\":{\"members\":[{\"label\":\"debounce\",\"insertText\":\"debounce(|)\",\"detail\":\"lodash (npm)\",\"type\":\"FUNCTION\"}],\"exports\":[]}}";
        Files.write(cacheFile.toPath(), legacyCache.getBytes(StandardCharsets.UTF_8));

        boolean loaded = TypeDefinitionIndexer.loadCachedDependencySymbols(root);
        assertEquals(false, loaded);
        assertEquals(false, cacheFile.exists());
    }
}
