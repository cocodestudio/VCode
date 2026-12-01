package com.cocode.vcode.ide.core.autocomplete;

import com.cocode.vcode.ide.core.completion.staticdata.StaticAssetReader;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.language.html.HtmlAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.html.HtmlDefinitions;
import com.cocode.vcode.ide.core.language.md.MarkdownAutoCompleteEngine;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies HTML attribute cursor offsets inside quotes and context-filtered PathAutoComplete
 * across HTML media/link/script/source tags and Markdown image/link targets.
 */
public class HtmlAttributeAndPathFilterTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File projectRoot;
    private File indexHtml;

    @Before
    public void setUp() throws Exception {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
        HtmlDefinitions.resetForTest();
        HtmlDefinitions.ensureLoaded();

        projectRoot = tempFolder.getRoot();
        new File(projectRoot, "assets/images").mkdirs();
        new File(projectRoot, "assets/audio").mkdirs();
        new File(projectRoot, "assets/video").mkdirs();
        touch(new File(projectRoot, "assets/images/logo.png"));
        touch(new File(projectRoot, "assets/images/hero.webp"));
        touch(new File(projectRoot, "assets/audio/song.mp3"));
        touch(new File(projectRoot, "assets/audio/clip.m4a"));
        touch(new File(projectRoot, "assets/video/intro.mp4"));
        touch(new File(projectRoot, "assets/video/demo.webm"));
        touch(new File(projectRoot, "assets/captions.vtt"));
        touch(new File(projectRoot, "assets/styles.css"));
        touch(new File(projectRoot, "assets/app.js"));
        touch(new File(projectRoot, "assets/README.md"));
        indexHtml = touch(new File(projectRoot, "index.html"));
    }

    @After
    public void tearDown() {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
        HtmlDefinitions.resetForTest();
    }

    private static File touch(File f) throws Exception {
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write("x".getBytes(StandardCharsets.UTF_8));
        }
        return f;
    }

    private static Set<String> labelsOf(List<CompletionItem> items) {
        Set<String> set = new HashSet<>();
        for (CompletionItem ci : items) set.add(ci.getLabel());
        return set;
    }

    @Test
    public void testHtmlAttributesPutCursorInsideEmptyQuotes() {
        Map<String, CompletionItem> globals = new HashMap<>();
        for (CompletionItem ci : HtmlDefinitions.getGlobalAttrs()) {
            globals.put(ci.getLabel(), ci);
        }
        for (String attr : new String[]{"class", "id", "style", "onclick"}) {
            CompletionItem item = globals.get(attr);
            assertNotNull("Attribute missing: " + attr, item);
            String insert = item.getEffectiveInsertText();
            assertEquals(attr + "=\"\"", insert);
            assertEquals("Cursor must sit between quotes for " + attr,
                    insert.length() - 1, item.getCursorOffset());
        }
        CompletionItem hidden = globals.get("hidden");
        assertNotNull(hidden);
        assertEquals(0, hidden.getCursorOffset());
    }

    @Test
    public void testHtmlTagSpecificPathFilteringAndFolderReTrigger() {
        HtmlAutoCompleteEngine htmlEngine = new HtmlAutoCompleteEngine();
        htmlEngine.setCurrentFile(indexHtml);

        String imgDoc = "<img src=\"assets/images/";
        List<CompletionItem> imgItems = htmlEngine.getSuggestions(imgDoc, imgDoc.length());
        Set<String> imgLabels = labelsOf(imgItems);
        assertTrue(imgLabels.contains("logo.png"));
        assertTrue(imgLabels.contains("hero.webp"));

        String imgRootDoc = "<img src=\"assets/";
        List<CompletionItem> imgRootItems = htmlEngine.getSuggestions(imgRootDoc, imgRootDoc.length());
        Set<String> imgRootLabels = labelsOf(imgRootItems);
        assertTrue("Folders must appear for navigation", imgRootLabels.contains("images/"));
        assertFalse("CSS files must not appear in <img src>", imgRootLabels.contains("styles.css"));
        assertFalse("JS files must not appear in <img src>", imgRootLabels.contains("app.js"));
        for (CompletionItem ci : imgRootItems) {
            if (ci.getType() == CompletionItem.Type.FOLDER) {
                assertTrue("FOLDER items must request continuous drilldown", ci.isCommitTriggerReRequest());
            }
        }

        String audioDoc = "<audio><source src=\"assets/audio/";
        Set<String> audioLabels = labelsOf(htmlEngine.getSuggestions(audioDoc, audioDoc.length()));
        assertTrue(audioLabels.contains("song.mp3"));
        assertTrue(audioLabels.contains("clip.m4a"));

        String audioInAssets = "<audio><source src=\"assets/";
        Set<String> audioFiltered = labelsOf(htmlEngine.getSuggestions(audioInAssets, audioInAssets.length()));
        assertTrue(audioFiltered.contains("audio/"));
        assertFalse("<audio><source> must exclude .vtt/.css", audioFiltered.contains("captions.vtt"));
        assertFalse("<audio><source> must exclude .css", audioFiltered.contains("styles.css"));

        String videoInAssets = "<video><source src=\"assets/video/";
        Set<String> videoLabels = labelsOf(htmlEngine.getSuggestions(videoInAssets, videoInAssets.length()));
        assertTrue(videoLabels.contains("intro.mp4"));
        assertTrue(videoLabels.contains("demo.webm"));

        String trackDoc = "<video><track src=\"assets/";
        Set<String> trackLabels = labelsOf(htmlEngine.getSuggestions(trackDoc, trackDoc.length()));
        assertTrue(trackLabels.contains("captions.vtt"));
        assertFalse(trackLabels.contains("styles.css"));

        String linkCssDoc = "<link rel=\"stylesheet\" href=\"assets/";
        Set<String> cssLinkLabels = labelsOf(htmlEngine.getSuggestions(linkCssDoc, linkCssDoc.length()));
        assertTrue(cssLinkLabels.contains("styles.css"));
        assertFalse(cssLinkLabels.contains("app.js"));
    }

    @Test
    public void testMarkdownImageVsLinkAndExternalUrlSuppression() {
        MarkdownAutoCompleteEngine mdEngine = new MarkdownAutoCompleteEngine();
        File mdFile = new File(projectRoot, "assets/README.md");
        mdEngine.setCurrentFile(mdFile);

        String imgMd = "![alt](images/";
        Set<String> mdImgLabels = labelsOf(mdEngine.getSuggestions(imgMd, imgMd.length()));
        assertTrue(mdImgLabels.contains("logo.png"));
        assertTrue(mdImgLabels.contains("hero.webp"));

        String imgRootMd = "![alt](";
        Set<String> mdImgRoot = labelsOf(mdEngine.getSuggestions(imgRootMd, imgRootMd.length()));
        assertTrue(mdImgRoot.contains("images/"));
        assertFalse("Markdown image must filter out non-image files", mdImgRoot.contains("captions.vtt"));
        assertFalse("Markdown image must filter out CSS files", mdImgRoot.contains("styles.css"));

        String linkMd = "[docs](./";
        Set<String> mdLinkLabels = labelsOf(mdEngine.getSuggestions(linkMd, linkMd.length()));
        assertTrue("Markdown link allows docs/styles/subfolders", mdLinkLabels.contains("styles.css"));

        String extMd = "[web](https://example.com/";
        assertTrue("External URLs must suppress local path completions",
                mdEngine.getSuggestions(extMd, extMd.length()).isEmpty());
    }
}
