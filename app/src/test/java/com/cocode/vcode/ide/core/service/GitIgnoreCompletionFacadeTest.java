package com.cocode.vcode.ide.core.service;


import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemKind;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying that .gitignore file path completion is routed asynchronously
 * through {@link LanguageServiceFacade} targeting {@link com.cocode.vcode.ide.core.language.api.GitIgnoreLanguagePlugin},
 * completely eliminating the UI-thread engine bypass.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class GitIgnoreCompletionFacadeTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private LanguageServiceFacade facade;
    private File gitIgnoreFile;

    @Before
    public void setUp() throws IOException {

        facade = LanguageServiceFacade.getInstance();
        DocumentStore.getInstance().clear();

        // Create sample project workspace structure
        tempFolder.newFolder("node_modules");
        tempFolder.newFolder("dist");
        tempFolder.newFile("package.json");
        tempFolder.newFile("README.md");
        gitIgnoreFile = tempFolder.newFile(".gitignore");
    }

    @After
    public void tearDown() {
        if (facade != null) {
            facade.shutdown();
        }
    }

    @Test
    public void testGitIgnoreCompletionReturnsFolderAndFilePaths() throws InterruptedException {
        String uri = gitIgnoreFile.getAbsolutePath();
        String content = "no";
        facade.didOpen(uri, "gitignore", 1, content);

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<List<CompletionItem>> resultRef = new AtomicReference<>();

        // Cursor right after "no"
        facade.requestCompletion(uri, new LspPosition(0, 2), null, new Callback<List<CompletionItem>>() {
            @Override
            public void onResult(List<CompletionItem> result) {
                resultRef.set(result);
                latch.countDown();
            }
        });

        long deadline = System.currentTimeMillis() + 5000;
        while (latch.getCount() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
            ShadowLooper.idleMainLooper();
        }
        assertTrue("Completion request must finish within 5 seconds", latch.getCount() == 0);

        List<CompletionItem> items = resultRef.get();
        assertNotNull("Completion items must not be null", items);
        assertFalse("Completion items must not be empty for 'no' prefix", items.isEmpty());

        boolean foundNodeModules = false;
        for (CompletionItem item : items) {
            if (item.label != null && item.label.startsWith("node_modules")) {
                foundNodeModules = true;
                assertTrue("node_modules must be classified as a FOLDER or FILE",
                        item.kind == CompletionItemKind.FOLDER || item.kind == CompletionItemKind.FILE);
                break;
            }
        }
        assertTrue("Expected 'node_modules' in completion suggestions", foundNodeModules);
    }

    @Test
    public void testGitIgnoreCompletionSuppressedOnCommentLines() throws InterruptedException {
        String uri = gitIgnoreFile.getAbsolutePath();
        String content = "# no";
        facade.didOpen(uri, "gitignore", 1, content);

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<List<CompletionItem>> resultRef = new AtomicReference<>();

        // Cursor at the end of the comment
        facade.requestCompletion(uri, new LspPosition(0, 4), null, new Callback<List<CompletionItem>>() {
            @Override
            public void onResult(List<CompletionItem> result) {
                resultRef.set(result);
                latch.countDown();
            }
        });

        long deadline = System.currentTimeMillis() + 5000;
        while (latch.getCount() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
            ShadowLooper.idleMainLooper();
        }
        assertTrue("Completion request must finish within 5 seconds", latch.getCount() == 0);

        List<CompletionItem> items = resultRef.get();
        assertNotNull(items);
        assertTrue("Completions must be suppressed on comment lines in .gitignore", items.isEmpty());
    }
}
