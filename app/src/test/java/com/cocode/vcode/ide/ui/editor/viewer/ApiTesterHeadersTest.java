package com.cocode.vcode.ide.ui.editor.viewer;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying that the API headers configuration asset is correctly located at
 * data/api_headers.json and properly loaded by ApiTesterViewer.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class ApiTesterHeadersTest {

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        context.setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight);
    }

    @Test
    public void testApiHeadersAssetExistsAndContainsStandardHeaders() throws Exception {
        try (InputStream is = context.getAssets().open("data/api_headers.json");
             BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }

            JSONObject json = new JSONObject(sb.toString());
            assertTrue("JSON headers must include Content-Type", json.has("Content-Type"));
            assertTrue("JSON headers must include Authorization", json.has("Authorization"));
            assertTrue("JSON headers must include Accept", json.has("Accept"));

            JSONArray contentTypes = json.getJSONArray("Content-Type");
            assertNotNull(contentTypes);
            assertFalse(contentTypes.length() == 0);

            boolean hasJsonType = false;
            for (int i = 0; i < contentTypes.length(); i++) {
                if ("application/json".equals(contentTypes.getString(i))) {
                    hasJsonType = true;
                    break;
                }
            }
            assertTrue("Content-Type values must contain application/json", hasJsonType);
        }
    }

    @Test
    public void testApiTesterViewerInitializesHeadersDictionary() {
        ApiTesterViewer viewer = new ApiTesterViewer();
        assertNotNull(viewer.getView(context, null));
    }
}

