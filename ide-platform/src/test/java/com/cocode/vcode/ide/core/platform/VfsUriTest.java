package com.cocode.vcode.ide.core.platform;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;

/**
 * Pure-JVM tests for {@link VfsUri} verifying SAF percent-encoding preservation, file URIs,
 * Windows drive paths, and segment decoding semantics.
 */
public class VfsUriTest {

    @Test
    public void safContentUri_preservesRawPercentEncodingAndDecodesLastSegment() {
        String saf = "content://com.android.externalstorage.documents/tree/primary%3AProjects/document/primary%3AProjects%2Fdemo%2Fapp%2B1.js";
        VfsUri uri = VfsUri.parse(saf);

        assertEquals(saf, uri.toString());
        assertEquals(saf, uri.getRaw());
        assertEquals("content", uri.getScheme());
        assertEquals("com.android.externalstorage.documents", uri.getAuthority());
        assertEquals("primary:Projects/demo/app+1.js", uri.getLastPathSegment());
        assertTrue(uri.isContentUri());
        assertFalse(uri.isFileUri());
        assertNull(uri.toFile());
    }

    @Test
    public void fromFile_andFileUri_roundTripCleanly() {
        File f = new File("/tmp/vcode/index.html");
        VfsUri uri = VfsUri.fromFile(f);

        assertEquals("file", uri.getScheme());
        assertTrue(uri.isFileUri());
        assertFalse(uri.isContentUri());
        assertEquals("index.html", uri.getLastPathSegment());
        assertNotNull(uri.toFile());
        assertEquals(f.getAbsoluteFile(), uri.toFile().getAbsoluteFile());
    }

    @Test
    public void httpPreviewUri_parsesPathAndQueryCleanly() {
        VfsUri uri = VfsUri.parse("http://127.0.0.1:4200/src/main.js?t=123#top");

        assertEquals("http", uri.getScheme());
        assertEquals("127.0.0.1:4200", uri.getAuthority());
        assertEquals("/src/main.js", uri.getPath());
        assertEquals("t=123", uri.getQuery());
        assertEquals("main.js", uri.getLastPathSegment());
        assertNull(uri.toFile());
    }

    @Test
    public void windowsPath_isNotMisreadAsScheme() {
        VfsUri uri = VfsUri.parse("C:\\workspace\\demo\\app.ts");
        assertNull(uri.getScheme());
        assertFalse(uri.isContentUri());
        assertEquals("app.ts", uri.getLastPathSegment());
    }
}
