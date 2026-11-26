package com.cocode.vcode.ide.platform;

import android.content.Context;
import android.content.res.AssetManager;

import com.cocode.vcode.ide.core.platform.AssetProvider;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

/**
 * Android implementation of {@link AssetProvider} delegating to the application {@link AssetManager}.
 */
public final class AndroidAssetProvider implements AssetProvider {

    private final AssetManager assetManager;

    public AndroidAssetProvider(@NonNull Context context) {
        Objects.requireNonNull(context, "context");
        Context appCtx = context.getApplicationContext();
        this.assetManager = (appCtx != null ? appCtx : context).getAssets();
    }

    @NonNull
    @Override
    public InputStream open(@NonNull String assetPath) throws IOException {
        return assetManager.open(assetPath);
    }

    @Override
    public boolean exists(@NonNull String assetPath) {
        if (assetPath == null || assetPath.isEmpty()) {
            return false;
        }
        try (InputStream ignored = assetManager.open(assetPath)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
