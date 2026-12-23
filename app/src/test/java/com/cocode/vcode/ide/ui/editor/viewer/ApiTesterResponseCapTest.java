package com.cocode.vcode.ide.ui.editor.viewer;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Verifies streaming response bounds, truncation notices, and format/highlight thresholds
 * in {@link ApiTesterViewer} so oversized payloads cannot trigger OOM or UI layout ANRs.
 */
public class ApiTesterResponseCapTest {

    @Test
    public void smallResponseIsCapturedWithoutTruncation() throws IOException {
        String body = "{\"ok\":true,\"items\":[1,2,3]}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);

        ApiTesterViewer.ResponsePayload payload = ApiTesterViewer.readStreamBounded(
                new ByteArrayInputStream(bytes),
                ApiTesterViewer.MAX_CAPTURE_BYTES,
                ApiTesterViewer.MAX_DRAIN_BYTES
        );

        assertFalse(payload.truncated);
        assertFalse(payload.hitDrainCeiling);
        assertEquals(bytes.length, payload.totalBytes);
        assertEquals(body, payload.text);
        assertEquals(bytes.length + " B", ApiTesterViewer.formatPayloadSize(payload));
    }

    @Test
    public void responseLargerThanCaptureCapIsTruncatedAndCountsExactBytes() throws IOException {
        int totalSize = 300 * 1024;
        byte[] bytes = new byte[totalSize];
        Arrays.fill(bytes, (byte) 'a');

        ApiTesterViewer.ResponsePayload payload = ApiTesterViewer.readStreamBounded(
                new ByteArrayInputStream(bytes),
                ApiTesterViewer.MAX_CAPTURE_BYTES,
                ApiTesterViewer.MAX_DRAIN_BYTES
        );

        assertTrue(payload.truncated);
        assertFalse(payload.hitDrainCeiling);
        assertEquals(totalSize, payload.totalBytes);
        assertEquals(ApiTesterViewer.MAX_CAPTURE_BYTES, payload.text.length());
        assertTrue(ApiTesterViewer.formatPayloadSize(payload).contains("truncated"));
    }

    @Test
    public void responseLargerThanDrainCeilingStopsReadingSafely() throws IOException {
        int totalSize = 5 * 1024 * 1024;
        byte[] bytes = new byte[totalSize];
        Arrays.fill(bytes, (byte) 'x');

        ApiTesterViewer.ResponsePayload payload = ApiTesterViewer.readStreamBounded(
                new ByteArrayInputStream(bytes),
                ApiTesterViewer.MAX_CAPTURE_BYTES,
                ApiTesterViewer.MAX_DRAIN_BYTES
        );

        assertTrue(payload.truncated);
        assertTrue(payload.hitDrainCeiling);
        assertEquals(ApiTesterViewer.MAX_CAPTURE_BYTES, payload.text.length());
        assertTrue(ApiTesterViewer.formatPayloadSize(payload).contains("+ (truncated)"));
    }

    @Test
    public void truncatedJsonSkipsFormattingAndAppendsNotice() {
        String compactJson = "{\"a\":1,\"b\":2}";
        CharSequence rendered = ApiTesterViewer.prepareResponseText(compactJson, true, null);
        String out = rendered.toString();

        assertTrue(out.startsWith(compactJson));
        assertTrue(out.endsWith(ApiTesterViewer.TRUNCATION_NOTICE));
    }

    @Test
    public void oversizedUntruncatedJsonBypassesPrettyFormatting() {
        StringBuilder sb = new StringBuilder(ApiTesterViewer.MAX_FORMAT_CHARS + 32);
        sb.append("{\"k\":\"");
        for (int i = 0; i < ApiTesterViewer.MAX_FORMAT_CHARS + 10; i++) {
            sb.append('z');
        }
        sb.append("\"}");
        String raw = sb.toString();

        CharSequence rendered = ApiTesterViewer.prepareResponseText(raw, false, null);
        assertEquals(raw.length(), rendered.length());
        assertFalse(rendered.toString().contains("\n"));
    }
}
