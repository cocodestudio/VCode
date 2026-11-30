package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.platform.AssetProvider;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Asset reader for static-completion JSON files. Bridges the production {@link AssetProvider}
 * port with in-memory test overrides and local disk asset fallbacks.
 */
public final class StaticAssetReader {

    private static final Map<String, String> overrides = new HashMap<>();
    private static final ConcurrentHashMap<String, String> assetCache = new ConcurrentHashMap<>();
    private static volatile AssetProvider assetProvider;

    private StaticAssetReader() {
    }

    /**
     * Binds the active {@link AssetProvider} for production or headless test runs.
     */
    public static void setAssetProvider(@Nullable AssetProvider provider) {
        assetProvider = provider;
    }

    @Nullable
    public static AssetProvider getAssetProvider() {
        return assetProvider;
    }

    /**
     * Test injection: provides a raw JSON string for an asset path ahead of bundled assets.
     */
    public static void setAssetOverride(String assetPath, String json) {
        if (assetPath == null) return;
        assetCache.remove(assetPath);
        if (json == null) {
            overrides.remove(assetPath);
        } else {
            overrides.put(assetPath, json);
        }
    }

    /**
     * Clears cached raw unparsed asset strings from memory after binary indices are populated.
     */
    public static void clearRawJsonStrings() {
        assetCache.clear();
    }

    public static boolean hasAssetOverride(String assetPath) {
        return assetPath != null && overrides.containsKey(assetPath);
    }

    public static synchronized void resetForTest() {
        overrides.clear();
        assetCache.clear();
        assetProvider = null;
    }

    public static String readAsset(String assetPath) {
        if (assetPath == null) return "";
        String ovr = overrides.get(assetPath);
        if (ovr != null) return ovr;

        String cached = assetCache.get(assetPath);
        if (cached != null) return cached;

        AssetProvider provider = assetProvider;
        if (provider != null) {
            try (InputStream is = provider.open(assetPath);
                 BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(line);
                }
                String result = sb.toString();
                assetCache.put(assetPath, result);
                return result;
            } catch (Exception ignored) {
                // Fall through to workspace disk asset fallback for unit tests
            }
        }

        File file = resolveLocalAssetFile(assetPath);
        if (file != null) {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(line);
                }
                String result = sb.toString();
                assetCache.put(assetPath, result);
                return result;
            } catch (Exception ignored) {
            }
        }
        return "";
    }

    public static InputStream openAssetStream(String assetPath) throws IOException {
        if (assetPath == null) throw new FileNotFoundException("Asset path is null");
        String ovr = overrides.get(assetPath);
        if (ovr != null) {
            return new ByteArrayInputStream(ovr.getBytes(StandardCharsets.UTF_8));
        }

        AssetProvider provider = assetProvider;
        if (provider != null) {
            try {
                return provider.open(assetPath);
            } catch (Exception ignored) {
            }
        }

        File file = resolveLocalAssetFile(assetPath);
        if (file != null) {
            return new FileInputStream(file);
        }

        throw new FileNotFoundException("Asset not found: " + assetPath);
    }

    @Nullable
    private static File resolveLocalAssetFile(@Nullable String assetPath) {
        if (assetPath == null) return null;
        String[] roots = {"app/src/main/assets", "../app/src/main/assets", "src/main/assets"};
        for (String root : roots) {
            File candidate = new File(root, assetPath);
            if (candidate.exists() && candidate.isFile()) {
                return candidate;
            }
        }
        return null;
    }
}
