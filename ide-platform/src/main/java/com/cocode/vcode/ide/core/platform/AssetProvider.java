package com.cocode.vcode.ide.core.platform;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.io.IOException;
import java.io.InputStream;

/**
 * Pure-Java port for reading read-only bundled assets without depending on Android {@code Context}.
 */
public interface AssetProvider {

    /**
     * Opens a stream for the given asset-relative path (e.g. {@code "data/emmet.json"}).
     */
    @NonNull
    InputStream open(@NonNull String assetPath) throws IOException;

    /**
     * Returns true when an asset exists at {@code assetPath}.
     */
    boolean exists(@NonNull String assetPath);
}
