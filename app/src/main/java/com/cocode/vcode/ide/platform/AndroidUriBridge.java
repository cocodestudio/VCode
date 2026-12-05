package com.cocode.vcode.ide.platform;

import android.net.Uri;

import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

/**
 * Boundary adapter translating between Android {@link Uri} instances and pure-Java {@link VfsUri}.
 * Only UI and Android platform classes may call this bridge.
 */
public final class AndroidUriBridge {

    private AndroidUriBridge() {
    }

    @Nullable
    public static VfsUri toVfsUri(@Nullable Uri uri) {
        return uri != null ? VfsUri.parse(uri.toString()) : null;
    }

    @Nullable
    public static Uri toAndroidUri(@Nullable VfsUri uri) {
        return uri != null ? Uri.parse(uri.getRaw()) : null;
    }
}
