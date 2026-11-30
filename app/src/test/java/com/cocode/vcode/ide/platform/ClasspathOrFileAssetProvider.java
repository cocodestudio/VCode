package com.cocode.vcode.ide.platform;

import com.cocode.vcode.ide.core.platform.AssetProvider;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure-JVM {@link AssetProvider} reading from in-memory test overrides, test resource roots,
 * or classpath resources so core services execute without an Android context.
 */
public final class ClasspathOrFileAssetProvider implements AssetProvider {

    private final Map<String, String> overrides = new ConcurrentHashMap<>();
    private final File assetRootDir;

    public ClasspathOrFileAssetProvider() {
        this(new File("src/main/assets"));
    }

    public ClasspathOrFileAssetProvider(@NonNull File assetRootDir) {
        this.assetRootDir = assetRootDir;
    }

    public void setOverride(@NonNull String assetPath, @NonNull String content) {
        overrides.put(assetPath, content);
    }

    public void clearOverrides() {
        overrides.clear();
    }

    @NonNull
    @Override
    public InputStream open(@NonNull String assetPath) throws IOException {
        String override = overrides.get(assetPath);
        if (override != null) {
            return new ByteArrayInputStream(override.getBytes(StandardCharsets.UTF_8));
        }

        File file = resolveAssetFile(assetPath);
        if (file != null && file.isFile()) {
            return new FileInputStream(file);
        }

        InputStream cpStream = getClass().getClassLoader() != null
                ? getClass().getClassLoader().getResourceAsStream(assetPath)
                : null;
        if (cpStream != null) {
            return cpStream;
        }
        throw new FileNotFoundException("Asset not found: " + assetPath);
    }

    @Override
    public boolean exists(@NonNull String assetPath) {
        if (overrides.containsKey(assetPath)) {
            return true;
        }
        File file = resolveAssetFile(assetPath);
        if (file != null && file.isFile()) {
            return true;
        }
        return getClass().getClassLoader() != null
                && getClass().getClassLoader().getResource(assetPath) != null;
    }

    private File resolveAssetFile(String assetPath) {
        File direct = new File(assetRootDir, assetPath);
        if (direct.isFile()) {
            return direct;
        }
        // Fallback when running Gradle test tasks from repository root vs module root.
        File fromRepoRoot = new File("app/src/main/assets", assetPath);
        if (fromRepoRoot.isFile()) {
            return fromRepoRoot;
        }
        File fromSubmodule = new File("../app/src/main/assets", assetPath);
        return fromSubmodule.isFile() ? fromSubmodule : null;
    }
}
