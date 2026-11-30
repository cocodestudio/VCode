package com.cocode.vcode.ide.core.terminal.userland;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;

/**
 * Pure-Java runtime path and ABI descriptor passed into userland bootstrap,
 * PRoot, and SELinux routing services without holding an Android {@code Context}.
 */
public final class UserlandEnvironment {

    private final File filesDir;
    private final File cacheDir;
    @Nullable
    private final String nativeLibraryDir;
    private final int sdkInt;
    private final String[] supportedAbis;

    public UserlandEnvironment(@NonNull File filesDir,
                               @Nullable File cacheDir,
                               @Nullable String nativeLibraryDir,
                               int sdkInt,
                               @Nullable String[] supportedAbis) {
        this.filesDir = filesDir;
        this.cacheDir = cacheDir != null ? cacheDir : new File(filesDir, "cache");
        this.nativeLibraryDir = nativeLibraryDir;
        this.sdkInt = sdkInt;
        this.supportedAbis = supportedAbis != null ? supportedAbis : new String[0];
    }

    @NonNull public File getFilesDir() { return filesDir; }
    @NonNull public File getCacheDir() { return cacheDir; }
    @Nullable public String getNativeLibraryDir() { return nativeLibraryDir; }
    public int getSdkInt() { return sdkInt; }
    @NonNull public String[] getSupportedAbis() { return supportedAbis; }

    @NonNull public File getPrefixDir() { return new File(filesDir, "usr"); }
    @NonNull public File getBinDir() { return new File(getPrefixDir(), "bin"); }
    @NonNull public File getLibDir() { return new File(getPrefixDir(), "lib"); }
    @NonNull public File getEtcDir() { return new File(getPrefixDir(), "etc"); }
    @NonNull public File getTmpDir() { return new File(getPrefixDir(), "tmp"); }
    @NonNull public File getVarDir() { return new File(getPrefixDir(), "var"); }
    @NonNull public File getDpkgDir() { return new File(getVarDir(), "lib/dpkg"); }
    @NonNull public File getBashFile() { return new File(getBinDir(), "bash"); }
    @NonNull public File getPkgFile() { return new File(getBinDir(), "pkg"); }
    @NonNull public File getHomeDir() { return new File(filesDir, "home"); }
}
