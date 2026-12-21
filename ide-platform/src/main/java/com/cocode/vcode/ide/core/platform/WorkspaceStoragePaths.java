package com.cocode.vcode.ide.core.platform;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Pure-JVM resolver for per-workspace derived caches and terminal history stored under
 * app-private storage instead of polluting project roots or external folders with {@code .vcode/}.
 */
public final class WorkspaceStoragePaths {

    private static final String INDEX_CACHE_ROOT = "workspace_index";
    private static final String SYMBOLS_SUBDIR = "symbols";
    private static final String LIVE_SYMBOLS_FILE = "live_symbols.bin";
    private static final String DEPS_SYMBOLS_FILE = "deps_symbols.idx";
    private static final String TERMINAL_HISTORY_ROOT = "terminal_history";
    private static final String HISTORY_FILE = "history";
    private static final String TEST_FALLBACK_ROOT = "vcode_workspace_storage";

    private WorkspaceStoragePaths() {
    }

    /**
     * Returns a stable 16-hex-character SHA-256 key derived from the workspace canonical path
     * (falling back to the absolute path when canonicalization fails).
     */
    @NonNull
    public static String workspaceKey(@NonNull File projectRoot) {
        String rawPath;
        try {
            rawPath = projectRoot.getCanonicalPath();
        } catch (Exception ignored) {
            rawPath = projectRoot.getAbsolutePath();
        }
        String normalized = rawPath.replace('\\', '/');
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(normalized.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                int b = hash[i] & 0xFF;
                if (b < 0x10) {
                    hex.append('0');
                }
                hex.append(Integer.toHexString(b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is required on every JVM/Android runtime; fallback only guards hypothetical environments.
            return String.format("%016x", normalized.hashCode() & 0xFFFFFFFFL);
        }
    }

    @NonNull
    public static File indexCacheDir(@NonNull File projectRoot) {
        return new File(new File(resolveCacheBaseDir(), INDEX_CACHE_ROOT), workspaceKey(projectRoot));
    }

    @NonNull
    public static File symbolStoreDir(@NonNull File projectRoot) {
        return new File(indexCacheDir(projectRoot), SYMBOLS_SUBDIR);
    }

    @NonNull
    public static File liveSymbolsFile(@NonNull File projectRoot) {
        return new File(indexCacheDir(projectRoot), LIVE_SYMBOLS_FILE);
    }

    @NonNull
    public static File depsSymbolsFile(@NonNull File projectRoot) {
        return new File(indexCacheDir(projectRoot), DEPS_SYMBOLS_FILE);
    }

    @NonNull
    public static File terminalHistoryFile(@NonNull File projectRoot) {
        return new File(new File(new File(resolveFilesBaseDir(), TERMINAL_HISTORY_ROOT), workspaceKey(projectRoot)),
                HISTORY_FILE);
    }

    @NonNull
    private static File resolveCacheBaseDir() {
        StoragePaths paths = StoragePaths.Global.get();
        if (paths != null) {
            return paths.cacheDir();
        }
        return new File(new File(System.getProperty("java.io.tmpdir", "."), TEST_FALLBACK_ROOT), "cache");
    }

    @NonNull
    private static File resolveFilesBaseDir() {
        StoragePaths paths = StoragePaths.Global.get();
        if (paths != null) {
            return paths.filesDir();
        }
        return new File(new File(System.getProperty("java.io.tmpdir", "."), TEST_FALLBACK_ROOT), "files");
    }
}
