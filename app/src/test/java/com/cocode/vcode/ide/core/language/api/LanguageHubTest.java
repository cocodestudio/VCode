package com.cocode.vcode.ide.core.language.api;

import android.content.Context;

import androidx.annotation.NonNull;

import com.cocode.vcode.ide.core.events.Disposable;
import com.cocode.vcode.ide.core.extension.ExtensionContext;
import com.cocode.vcode.ide.core.extension.ExtensionHost;
import com.cocode.vcode.ide.core.extension.ExtensionManifest;
import com.cocode.vcode.ide.core.extension.VCodePlugin;
import com.cocode.vcode.ide.core.lsp.LspServer;
import com.cocode.vcode.ide.core.lsp.middleware.LspMiddleware;
import com.cocode.vcode.ide.core.model.FileType;

import org.junit.After;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies {@link LanguageHub} plugin discovery, declarative {@link LanguageDescriptor}
 * metadata, {@link Disposable} cleanup across extensions, and middleware ordering.
 */
public class LanguageHubTest {

    @After
    public void tearDown() {
        LanguageHub.getInstance().reset();
        ExtensionHost.getInstance().shutdown();
    }

    @Test
    public void builtInDiscovery_byExtensionUriAndLanguageId() {
        LanguageHub hub = LanguageHub.getInstance();

        assertEquals("javascript", hub.getPlugin("javascript").getLanguageId());
        assertEquals("javascript", hub.getPluginForExtension("mjs").getLanguageId());
        assertEquals("javascript", hub.getPluginForUri("file:///project/src/app.jsx").getLanguageId());

        assertEquals("typescript", hub.getPluginForUri("/repo/index.tsx").getLanguageId());
        assertEquals("html", hub.getPluginForExtension(".htm").getLanguageId());
        assertEquals("css", hub.getPluginForExtension("scss").getLanguageId());
        assertEquals("json", hub.getPluginForExtension("webmanifest").getLanguageId());
        assertEquals("markdown", hub.getPluginForExtension("md").getLanguageId());
        assertEquals("gitignore", hub.getPluginForUri("/repo/.gitignore").getLanguageId());
        assertEquals("svg", hub.resolveLanguageId("icon.svg"));
        assertEquals("csv", hub.resolveLanguageId("table.csv"));
        assertEquals("plaintext", hub.resolveLanguageId("notes.txt"));
    }

    @Test
    public void dynamicPluginRegistration_cleansUpOnDisposableAndExtensionUnload() {
        LanguageHub hub = LanguageHub.getInstance();

        LanguageDescriptor kotlinDesc = LanguageDescriptor.builder("kotlin")
                .displayName("Kotlin")
                .extensions("kt", "kts")
                .lineComment("//")
                .blockComment("/*", "*/")
                .triggerCharacters(".:")
                .previewKind(LanguageDescriptor.PreviewKind.NONE)
                .build();

        LanguagePlugin kotlinPlugin = new LanguagePlugin() {
            @NonNull
            @Override
            public LanguageDescriptor getDescriptor() {
                return kotlinDesc;
            }

            @Override
            public LspServer createLspServer(@NonNull Context context) {
                return null;
            }
        };

        Disposable disposable = hub.registerPluginDisposable(kotlinPlugin);
        assertEquals(kotlinPlugin, hub.getPlugin("kotlin"));
        assertEquals(kotlinPlugin, hub.getPluginForExtension("kt"));
        assertEquals(kotlinPlugin, hub.getPluginForUri("file:///MainActivity.kts"));

        disposable.dispose();
        assertNull(hub.getPlugin("kotlin"));
        assertNull(hub.getPluginForExtension("kt"));

        // Verify ExtensionHost + ExtensionContext automatically dispose LanguageHub registrations
        ExtensionManifest manifest = new ExtensionManifest(
                "ext.kotlin", "kotlin", "1.0.0", "Kotlin Support", "Kotlin language support", null);
        ExtensionHost.getInstance().activatePlugin(manifest, new VCodePlugin() {
            @Override
            public void initialize(@NonNull ExtensionContext context) {
                context.registerLanguagePlugin(kotlinPlugin);
            }

            @Override
            public void deactivate() {
            }
        }, null);

        assertEquals(kotlinPlugin, hub.getPlugin("kotlin"));
        ExtensionHost.getInstance().unloadExtension("ext.kotlin");
        assertNull(hub.getPlugin("kotlin"));
        assertNull(hub.getPluginForExtension("kts"));
    }

    @Test
    public void descriptorMetadata_exposesCommentTriggersAndPureJavaPreviewKind() {
        LanguageHub hub = LanguageHub.getInstance();

        LanguageDescriptor html = hub.getDescriptorForFileType(FileType.HTML);
        assertNotNull(html);
        assertEquals("<!--", html.getBlockCommentStart());
        assertEquals("-->", html.getBlockCommentEnd());
        assertTrue(html.getTriggerCharacters().contains("<"));
        assertEquals(LanguageDescriptor.PreviewKind.HTML, html.getPreviewKind());
        assertFalse("HTML uses external preview, not inline editor preview", html.supportsInlinePreview());

        LanguageDescriptor md = hub.getDescriptorForFileType(FileType.MARKDOWN);
        assertNotNull(md);
        assertEquals(LanguageDescriptor.PreviewKind.MARKDOWN, md.getPreviewKind());
        assertTrue(md.supportsInlinePreview());

        LanguageDescriptor svg = hub.getDescriptorForFileType(FileType.SVG);
        assertNotNull(svg);
        assertEquals(LanguageDescriptor.PreviewKind.SVG, svg.getPreviewKind());
        assertTrue(svg.supportsInlinePreview());

        LanguageDescriptor csv = hub.getDescriptorForFileType(FileType.CSV);
        assertNotNull(csv);
        assertEquals(LanguageDescriptor.PreviewKind.CSV, csv.getPreviewKind());
        assertTrue(csv.supportsInlinePreview());
    }

    @Test
    public void middlewares_preserveRegistrationOrderAndAvoidDuplicates() {
        LanguageHub hub = LanguageHub.getInstance();
        int baseSize = hub.getMiddlewares().size();

        LspMiddleware first = new LspMiddleware() {};
        LspMiddleware second = new LspMiddleware() {};

        hub.addMiddleware(first);
        hub.addMiddleware(first); // duplicate ignored
        hub.addMiddleware(second);

        List<LspMiddleware> middlewares = hub.getMiddlewares();
        assertEquals(baseSize + 2, middlewares.size());
        assertEquals(first, middlewares.get(baseSize));
        assertEquals(second, middlewares.get(baseSize + 1));

        hub.removeMiddleware(first);
        hub.removeMiddleware(second);
        assertEquals(baseSize, hub.getMiddlewares().size());
    }
}
