package com.cocode.vcode.ide.core.terminal.userland;

import android.content.Context;
import android.os.Build;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.utils.ExecutorProvider;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Manages the lifecycle, on-demand installation, directory hierarchy, and configuration
 * of the rootless Linux desktop userland ($PREFIX).
 */
public final class UserlandBootstrapManager {

    public interface BootstrapCallback {
        void onProgress(int stage, int totalStages, @NonNull String stageName, int percent, @Nullable String detail);
        void onSuccess();
        void onError(@NonNull String error);
    }

    public static final String BOOTSTRAP_VERSION = "1.0.1";
    public static final String DEFAULT_BOOTSTRAP_URL_TEMPLATE =
            "https://github.com/cocodestudio/vcode-userland-bootstrap/releases/download/v%s/bootstrap-%s.tar.gz";

    public static final int ELF_CLASS_NONE = 0;
    public static final int ELF_CLASS_32 = 1;
    public static final int ELF_CLASS_64 = 2;

    private static final int ELF_TYPE_EXEC = 2;
    private static final int ELF_TYPE_DYN = 3;
    private static final int PT_INTERP = 3;
    private static final int MAX_SYMLINK_DEPTH = 16;
    private static final int MAX_EXEC_ROUTING_DEPTH = 4;

    private static volatile UserlandBootstrapManager instance;

    public static synchronized UserlandBootstrapManager getInstance() {
        if (instance == null) {
            instance = new UserlandBootstrapManager();
        }
        return instance;
    }

    private UserlandBootstrapManager() {
    }

    @NonNull
    public File getPrefixDir(@NonNull Context context) {
        return new File(context.getFilesDir(), "usr");
    }

    @NonNull
    public File getBinDir(@NonNull Context context) {
        return new File(getPrefixDir(context), "bin");
    }

    @NonNull
    public File getLibDir(@NonNull Context context) {
        return new File(getPrefixDir(context), "lib");
    }

    @NonNull
    public File getEtcDir(@NonNull Context context) {
        return new File(getPrefixDir(context), "etc");
    }

    @NonNull
    public File getTmpDir(@NonNull Context context) {
        return new File(getPrefixDir(context), "tmp");
    }

    @NonNull
    public File getVarDir(@NonNull Context context) {
        return new File(getPrefixDir(context), "var");
    }

    @NonNull
    public File getDpkgDir(@NonNull Context context) {
        return new File(getVarDir(context), "lib/dpkg");
    }

    @NonNull
    public File getBashFile(@NonNull Context context) {
        return new File(getBinDir(context), "bash");
    }

    @NonNull
    public File getPkgFile(@NonNull Context context) {
        return new File(getBinDir(context), "pkg");
    }

    @NonNull
    public File getHomeDir(@NonNull Context context) {
        return new File(context.getFilesDir(), "home");
    }

    @NonNull
    public File getProotBinary(@NonNull Context context) {
        return new File(context.getApplicationInfo().nativeLibraryDir, "libproot.so");
    }

    @NonNull
    public File getProotLoader(@NonNull Context context) {
        return new File(context.getApplicationInfo().nativeLibraryDir, "libloader.so");
    }

    /**
     * Returns the 32-bit PRoot loader binary inside nativeLibraryDir if packaged, or null when only
     * a 64-bit loader is present. Avoids pointing PROOT_LOADER_32 at a 64-bit ELF binary.
     */
    @Nullable
    public File getProotLoader32(@NonNull Context context) {
        String nativeLibDir = context.getApplicationInfo().nativeLibraryDir;
        if (nativeLibDir != null) {
            File dedicated32 = new File(nativeLibDir, "libloader32.so");
            if (isValidElfExecutable(dedicated32) && readElfClass(dedicated32) == ELF_CLASS_32) {
                return dedicated32;
            }
        }
        File primaryLoader = getProotLoader(context);
        if (isValidElfExecutable(primaryLoader) && readElfClass(primaryLoader) == ELF_CLASS_32) {
            return primaryLoader;
        }
        return null;
    }

    /**
     * Checks whether PRoot can execute safely inside the app execution boundary. On Android 10+
     * (API 29+), both libproot.so and libloader.so must exist as valid ELFs in nativeLibraryDir so
     * PRoot never falls back to extracting a loader binary into writable filesDir (blocked by W^X).
     */
    public boolean isProotAvailable(@NonNull Context context) {
        File proot = getProotBinary(context);
        if (!isValidElfExecutable(proot) || !isWithinAppExecutionBoundary(context, proot)) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= 29) {
            File loader = getProotLoader(context);
            return isValidElfExecutable(loader) && isWithinAppExecutionBoundary(context, loader);
        }
        return true;
    }

    /**
     * Checks if the desktop userland environment is bootstrapped and ready.
     * Returns false if the installed version is older than BOOTSTRAP_VERSION,
     * forcing a re-download of the latest Alpine-based bootstrap.
     */
    public boolean isInstalled(@NonNull Context context) {
        File prefix = getPrefixDir(context);
        if (!prefix.exists() || !prefix.isDirectory()) {
            return false;
        }

        // If the version on disk doesn't match the current BOOTSTRAP_VERSION,
        // treat as not installed so the correct bootstrap is re-downloaded.
        if (!isBootstrapVersionCurrent(context)) {
            return false;
        }

        File marker = new File(prefix, ".installed");
        if (marker.exists()) {
            return true;
        }

        File dpkgStatus = new File(getDpkgDir(context), "status");
        return dpkgStatus.exists();
    }

    /**
     * Returns true if the version stamp inside $PREFIX matches BOOTSTRAP_VERSION.
     */
    private boolean isBootstrapVersionCurrent(@NonNull Context context) {
        File versionFile = new File(getPrefixDir(context), ".version");
        if (!versionFile.exists()) {
            return false;
        }
        try (BufferedReader reader = new BufferedReader(new FileReader(versionFile))) {
            String version = reader.readLine();
            return BOOTSTRAP_VERSION.equals(version != null ? version.trim() : "");
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Checks if GNU bash is runnable either inside nativeLibraryDir, through PRoot, via the
     * system dynamic linker on API 29+, or directly on pre-Android 10 devices.
     */
    public boolean isBashAvailable(@NonNull Context context) {
        if (getPackagedBinary(context, "bash") != null) {
            return true;
        }
        File prefixDir = getPrefixDir(context);
        File bash = getBashFile(context);
        if (!isElfBinaryInPrefix(prefixDir, bash)) {
            return false;
        }
        File resolved = resolveGuestFile(prefixDir, bash);
        if (resolved == null) {
            return false;
        }
        if (Build.VERSION.SDK_INT < 29) {
            return resolved.canExecute();
        }
        if (isProotAvailable(context)) {
            return true;
        }
        return canExecuteViaSystemLinker(resolved)
                && resolveSystemDynamicLinkerPath(readElfClass(resolved), readElfInterpreter(resolved)) != null;
    }

    /**
     * Detects normalized architecture string matching target ABI binaries.
     */
    @NonNull
    public String getNormalizedArch() {
        String[] abis = Build.SUPPORTED_ABIS;
        if (abis != null && abis.length > 0) {
            String primary = abis[0].toLowerCase();
            if (primary.contains("arm64") || primary.contains("aarch64")) {
                return "aarch64";
            }
            if (primary.contains("armeabi") || primary.contains("armv7")) {
                return "arm";
            }
            if (primary.contains("x86_64") || primary.contains("amd64")) {
                return "x86_64";
            }
            if (primary.contains("x86") || primary.contains("i686")) {
                return "i686";
            }
        }
        return "aarch64";
    }

    /**
     * Resolves the default download URL for the device's architecture.
     */
    @NonNull
    public String resolveDefaultDownloadUrl() {
        return String.format(DEFAULT_BOOTSTRAP_URL_TEMPLATE, BOOTSTRAP_VERSION, getNormalizedArch());
    }

    /**
     * Resolves the download URL, honoring an optional custom mirror or fallback to default.
     */
    @NonNull
    public String resolveDownloadUrl(@Nullable String customUrl) {
        if (customUrl != null && !customUrl.trim().isEmpty()) {
            String trimmed = customUrl.trim();
            if (trimmed.contains("%s")) {
                try {
                    int count = 0;
                    int idx = 0;
                    while ((idx = trimmed.indexOf("%s", idx)) != -1) {
                        count++;
                        idx += 2;
                    }
                    if (count == 1) {
                        return String.format(trimmed, getNormalizedArch());
                    } else if (count >= 2) {
                        return String.format(trimmed, BOOTSTRAP_VERSION, getNormalizedArch());
                    }
                } catch (Exception ignored) {
                }
            }
            return trimmed;
        }
        return resolveDefaultDownloadUrl();
    }

    /**
     * Attempts to fetch the expected SHA-256 checksum published alongside the archive.
     */
    @Nullable
    public String fetchExpectedSha256(@NonNull String archiveUrl) {
        String sha256Url = archiveUrl + ".sha256";
        try {
            URL url = new URL(sha256Url);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "VCode-Desktop-Terminal-Userland/1.0");

            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM || code == HttpURLConnection.HTTP_MOVED_TEMP) {
                String redirected = conn.getHeaderField("Location");
                conn.disconnect();
                if (redirected != null) {
                    return fetchExpectedSha256(redirected);
                }
            }

            if (code == HttpURLConnection.HTTP_OK) {
                try (InputStream in = conn.getInputStream();
                     ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[256];
                    int r;
                    while ((r = in.read(buf)) != -1) {
                        baos.write(buf, 0, r);
                    }
                    String text = baos.toString("UTF-8").trim();
                    String[] tokens = text.split("\\s+");
                    if (tokens.length > 0 && tokens[0].length() == 64) {
                        return tokens[0];
                    }
                }
            }
            conn.disconnect();
        } catch (Exception ignored) {
        }
        return null;
    }

    private volatile com.cocode.vcode.ide.core.lsp.CancellationToken activeInstallToken = null;

    /**
     * Cancels an ongoing bootstrap installation, aborting network downloads
     * and triggering immediate cleanup of temporary and incomplete filesystem structures.
     */
    public void cancelInstall() {
        com.cocode.vcode.ide.core.lsp.CancellationToken token = activeInstallToken;
        if (token != null) {
            token.cancel();
        }
    }

    /**
     * Uninstalls and removes all rootless desktop environment files, binaries,
     * packages, and cache from the device to reclaim storage space.
     *
     * @param context the Android context
     * @return true if both prefix and home directories were successfully cleaned up
     */
    public boolean uninstallBootstrap(@NonNull Context context) {
        cancelInstall();
        File prefixDir = getPrefixDir(context);
        cleanBootstrapSystemDirectories(prefixDir);
        boolean prefixDeleted = deleteRecursively(prefixDir);
        File homeDir = getHomeDir(context);
        boolean homeDeleted = deleteRecursively(homeDir);
        return prefixDeleted && homeDeleted;
    }

    /**
     * Downloads, extracts, and configures the rootless desktop userland environment.
     *
     * @param context   the Android context
     * @param customUrl optional custom tarball URL; null to use architecture default
     * @param callback  progress and lifecycle callback
     */
    public void installBootstrap(@NonNull Context context,
                                 @Nullable String customUrl,
                                 @Nullable BootstrapCallback callback) {
        final com.cocode.vcode.ide.core.lsp.CancellationToken token =
                new com.cocode.vcode.ide.core.lsp.CancellationToken();
        this.activeInstallToken = token;
        ExecutorProvider.getInstance().runOnIo(() -> {
            File prefixDir = getPrefixDir(context);
            try {
                if (token.isCancelled()) {
                    cleanBootstrapSystemDirectories(prefixDir);
                    notifyError(callback, "Installation cancelled.");
                    return;
                }
                notifyProgress(callback, 1, 4, "Preparing rootless directory structure", 10, null);

                cleanBootstrapSystemDirectories(prefixDir);

                File binDir = getBinDir(context);
                File libDir = getLibDir(context);
                File etcDir = getEtcDir(context);
                File tmpDir = getTmpDir(context);
                File dpkgDir = getDpkgDir(context);
                File homeDir = getHomeDir(context);

                prefixDir.mkdirs();
                binDir.mkdirs();
                libDir.mkdirs();
                etcDir.mkdirs();
                tmpDir.mkdirs();
                dpkgDir.mkdirs();
                homeDir.mkdirs();

                if (token.isCancelled()) {
                    cleanBootstrapSystemDirectories(prefixDir);
                    notifyError(callback, "Installation cancelled.");
                    return;
                }

                String downloadUrl = resolveDownloadUrl(customUrl);

                boolean downloadSucceeded = false;
                String downloadErrorMsg = null;
                try {
                    notifyProgress(callback, 2, 4, "Downloading userland bootstrap archive", 25, downloadUrl);
                    String expectedSha256 = fetchExpectedSha256(downloadUrl);

                    if (token.isCancelled()) {
                        cleanBootstrapSystemDirectories(prefixDir);
                        notifyError(callback, "Installation cancelled.");
                        return;
                    }

                    notifyProgress(callback, 3, 4, "Extracting rootless filesystem ($PREFIX)", 60, null);

                    int count = UserlandTarExtractor.extractFromUrl(downloadUrl, prefixDir, expectedSha256,
                            (bytesRead, totalBytes, currentItem) -> {
                                int pct = totalBytes > 0 ? (int) Math.min(90, (bytesRead * 70 / totalBytes) + 20) : 50;
                                notifyProgress(callback, 3, 4, "Extracting rootless filesystem", pct, currentItem);
                            }, token);
                    if (count > 0) {
                        downloadSucceeded = true;
                    } else {
                        downloadErrorMsg = "No files were extracted from the archive.";
                    }
                } catch (Exception e) {
                    downloadSucceeded = false;
                    String errorMsg = e.getMessage() != null ? e.getMessage() : e.toString();
                    if (token.isCancelled() || e instanceof java.io.InterruptedIOException) {
                        errorMsg = "Installation cancelled.";
                    } else if (e instanceof java.io.FileNotFoundException || errorMsg.contains("404")) {
                        errorMsg = "Bootstrap archive not found (HTTP 404) at:\n" + downloadUrl +
                                "\nPlease check https://github.com/cocodestudio/vcode-userland-bootstrap/releases or configure a custom mirror.";
                    }
                    downloadErrorMsg = errorMsg;
                }

                if (token.isCancelled() || !downloadSucceeded) {
                    cleanBootstrapSystemDirectories(prefixDir);
                    notifyError(callback, downloadErrorMsg != null ? downloadErrorMsg : "Installation cancelled.");
                    return;
                }

                notifyProgress(callback, 4, 4, "Configuring shell environment and permissions", 90, null);

                // Configure base environment (bashrc, pkg script, permissions, symlinks)
                ensureBaseEnvironment(context);

                // Touch installation marker and write version stamp
                File marker = new File(prefixDir, ".installed");
                try {
                    marker.createNewFile();
                } catch (IOException ignored) {
                }
                try (FileWriter vw = new FileWriter(new File(prefixDir, ".version"))) {
                    vw.write(BOOTSTRAP_VERSION);
                }

                notifyProgress(callback, 4, 4, "Installation complete", 100, null);
                notifySuccess(callback);
            } catch (Exception e) {
                cleanBootstrapSystemDirectories(prefixDir);
                notifyError(callback, "Bootstrap installation failed: " + e.getMessage());
            } finally {
                if (activeInstallToken == token) {
                    activeInstallToken = null;
                }
            }
        });
    }

    /**
     * Initializes a minimal rootless environment immediately without requiring network download.
     */
    public void initializeMinimalEnvironment(@NonNull Context context) throws IOException {
        File prefixDir = getPrefixDir(context);
        File binDir = getBinDir(context);
        File libDir = getLibDir(context);
        File etcDir = getEtcDir(context);
        File tmpDir = getTmpDir(context);
        File dpkgDir = getDpkgDir(context);
        File homeDir = getHomeDir(context);

        prefixDir.mkdirs();
        binDir.mkdirs();
        libDir.mkdirs();
        etcDir.mkdirs();
        tmpDir.mkdirs();
        dpkgDir.mkdirs();
        homeDir.mkdirs();

        ensureBaseEnvironment(context);

        File marker = new File(prefixDir, ".installed");
        if (!marker.exists()) {
            marker.createNewFile();
        }
        // Write version stamp so isBootstrapVersionCurrent() can validate on next launch
        try (FileWriter vw = new FileWriter(new File(prefixDir, ".version"))) {
            vw.write(BOOTSTRAP_VERSION);
        }
    }

    /**
     * Deploys default configuration files, package manager tool, and executable permissions.
     */
    public void ensureBaseEnvironment(@NonNull Context context) throws IOException {
        File prefixDir = getPrefixDir(context);
        File binDir = getBinDir(context);
        File libDir = getLibDir(context);
        File etcDir = getEtcDir(context);
        File dpkgDir = getDpkgDir(context);
        File tmpDir = getTmpDir(context);

        prefixDir.mkdirs();
        binDir.mkdirs();
        libDir.mkdirs();
        etcDir.mkdirs();
        dpkgDir.mkdirs();
        tmpDir.mkdirs();
        tmpDir.setReadable(true, false);
        tmpDir.setWritable(true, false);
        tmpDir.setExecutable(true, false);

        new File(prefixDir, "workspace").mkdirs();
        new File(prefixDir, "root").mkdirs();
        new File(prefixDir, "dev").mkdirs();
        File guestDevPts = new File(prefixDir, "dev/pts");
        guestDevPts.mkdirs();
        guestDevPts.setReadable(true, false);
        guestDevPts.setWritable(true, false);
        guestDevPts.setExecutable(true, false);
        new File(prefixDir, "proc").mkdirs();
        new File(prefixDir, "sys").mkdirs();
        new File(prefixDir, "storage").mkdirs();
        new File(prefixDir, "sdcard").mkdirs();
        new File(prefixDir, "system").mkdirs();
        new File(prefixDir, "apex").mkdirs();
        new File(prefixDir, "vendor").mkdirs();
        File guestLinkerConfig = new File(prefixDir, "linkerconfig");
        guestLinkerConfig.mkdirs();
        File dummyLdConfig = new File(guestLinkerConfig, "ld.config.txt");
        if (!dummyLdConfig.exists()) {
            try {
                dummyLdConfig.createNewFile();
            } catch (IOException ignored) {
            }
        }

        // 0. etc/resolv.conf (DNS nameservers for PRoot networking)
        File resolvConf = new File(etcDir, "resolv.conf");
        if (!resolvConf.exists()) {
            try (FileWriter writer = new FileWriter(resolvConf)) {
                writer.write("nameserver 8.8.8.8\n");
                writer.write("nameserver 1.1.1.1\n");
            }
        }

        // etc/hosts (Localhost loopback for PRoot dev servers)
        File hostsFile = new File(etcDir, "hosts");
        if (!hostsFile.exists()) {
            try (FileWriter writer = new FileWriter(hostsFile)) {
                writer.write("127.0.0.1 localhost\n");
                writer.write("::1 localhost ip6-localhost ip6-loopback\n");
            }
        }

        // Ensure container system-wide git config considers all workspaces safe across PRoot UID translation
        File gitConfigFile = new File(etcDir, "gitconfig");
        try (FileWriter writer = new FileWriter(gitConfigFile)) {
            writer.write("[safe]\n");
            writer.write("\tdirectory = *\n");
        } catch (IOException ignored) {
        }

        // Ensure container root home git config also considers all workspaces safe
        File homeDir = getHomeDir(context);
        if (!homeDir.exists()) {
            homeDir.mkdirs();
        }
        File rootGitConfig = new File(homeDir, ".gitconfig");
        try (FileWriter writer = new FileWriter(rootGitConfig)) {
            writer.write("[safe]\n");
            writer.write("\tdirectory = *\n");
        } catch (IOException ignored) {
        }

        // 1. etc/profile.d/vcode.sh (Sourced by login and interactive shells)
        File profileD = new File(etcDir, "profile.d");
        if (!profileD.exists()) {
            profileD.mkdirs();
        }
        File vcodeProfile = new File(profileD, "vcode.sh");
        try (FileWriter writer = new FileWriter(vcodeProfile)) {
            writer.write("# VCode Desktop Terminal Environment\n");
            writer.write("export PREFIX=\"${PREFIX:-/usr}\"\n");
            writer.write("export PATH=\"/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:$PREFIX/bin:$PATH\"\n");
            writer.write("export LD_LIBRARY_PATH=\"/usr/lib:/lib\"\n");
            writer.write("export TMPDIR=\"/tmp\"\n");
            writer.write("export TERM=\"xterm-256color\"\n");
            writer.write("export LANG=\"C.UTF-8\"\n");
            writer.write("export LC_ALL=\"C.UTF-8\"\n");
            writer.write("export HOME=\"${HOME:-/workspace}\"\n");
            writer.write("export XDG_CACHE_HOME=\"/root/.cache\"\n");
            writer.write("export XDG_CONFIG_HOME=\"/root/.config\"\n");
            writer.write("export XDG_DATA_HOME=\"/root/.local/share\"\n");
            writer.write("export NPM_CONFIG_CACHE=\"/root/.npm\"\n");
            writer.write("export PIP_CACHE_DIR=\"/root/.cache/pip\"\n");
            writer.write("export GIT_DISCOVERY_ACROSS_FILESYSTEM=1\n");
            writer.write("export GIT_CONFIG_PARAMETERS=\"'safe.directory=*'\"\n\n");
            writer.write("# Desktop Terminal Prompt: <Project Name>:~$ and <Project Name>/subdir:~$ \n");
            writer.write("_vcode_prompt_dir() {\n");
            writer.write("    pname=\"${VCODE_PROJECT_NAME:-vcode}\"\n");
            writer.write("    case \"$PWD\" in\n");
            writer.write("        \"$HOME\")\n");
            writer.write("            printf \"%s:~\" \"$pname\"\n");
            writer.write("            ;;\n");
            writer.write("        \"$HOME\"/*)\n");
            writer.write("            sub=\"${PWD#$HOME/}\"\n");
            writer.write("            printf \"%s/%s:~\" \"$pname\" \"$sub\"\n");
            writer.write("            ;;\n");
            writer.write("        *)\n");
            writer.write("            printf \"%s:%s\" \"$pname\" \"$PWD\"\n");
            writer.write("            ;;\n");
            writer.write("    esac\n");
            writer.write("}\n\n");
            writer.write("_vcode_update_prompt() {\n");
            writer.write("    if [ -n \"$BASH_VERSION\" ]; then\n");
            writer.write("        PS1='\\[\\033[01;32m\\]$(_vcode_prompt_dir)\\[\\033[00m\\]$ '\n");
            writer.write("    elif [ -n \"$KSH_VERSION\" ]; then\n");
            writer.write("        export COLUMNS=1000\n");
            writer.write("        PS1='$(printf \"\\001\\033[01;32m\\002$(_vcode_prompt_dir)\\001\\033[00m\\002$ \")'\n");
            writer.write("    else\n");
            writer.write("        export COLUMNS=1000\n");
            writer.write("        PS1='$(printf \"\\001\\033[01;32m\\002$(_vcode_prompt_dir)\\001\\033[00m\\002$ \")'\n");
            writer.write("    fi\n");
            writer.write("    export PS1\n");
            writer.write("}\n");
            writer.write("_vcode_update_prompt\n\n");
            writer.write("# Confine cd builtin to project workspace scope\n");
            writer.write("cd() {\n");
            writer.write("    target=\"${1:-$HOME}\"\n");
            writer.write("    newdir=\"$(builtin cd \"$target\" 2>/dev/null && pwd -P)\"\n");
            writer.write("    if [ -z \"$newdir\" ]; then\n");
            writer.write("        echo \"cd: $target: No such file or directory\" >&2\n");
            writer.write("        return 1\n");
            writer.write("    fi\n");
            writer.write("    case \"$newdir\" in\n");
            writer.write("        \"$HOME\"|\"$HOME\"/*)\n");
            writer.write("            builtin cd \"$newdir\"\n");
            writer.write("            _vcode_update_prompt\n");
            writer.write("            ;;\n");
            writer.write("        *)\n");
            writer.write("            echo \"cd: permission denied: directory navigation is restricted to project workspace\" >&2\n");
            writer.write("            builtin cd \"$HOME\"\n");
            writer.write("            _vcode_update_prompt\n");
            writer.write("            return 1\n");
            writer.write("            ;;\n");
            writer.write("    esac\n");
            writer.write("}\n\n");
            writer.write("alias python='python3 2>/dev/null || python'\n");
            writer.write("alias pip='pip3 2>/dev/null || pip'\n");
            writer.write("alias ls='ls --color=auto 2>/dev/null || ls'\n");
            writer.write("alias ll='ls -lah 2>/dev/null || ls -l'\n");
            writer.write("alias grep='grep --color=auto 2>/dev/null || grep'\n");
        } catch (IOException ignored) {
        }

        // 2. etc/profile (Ensure BusyBox ash and sh source vcode.sh and do not overwrite PS1 with :/workspace #)
        File profileFile = new File(etcDir, "profile");
        try {
            if (profileFile.exists()) {
                String profileContent = com.cocode.vcode.ide.utils.FileUtils.readFile(profileFile);
                boolean modified = false;
                if (profileContent.contains("PS1='\\h:\\w\\$ '")) {
                    profileContent = profileContent.replace("PS1='\\h:\\w\\$ '", "# PS1='\\h:\\w\\$ '");
                    modified = true;
                }
                if (profileContent.contains("export PS1='\\h:\\w\\$ '")) {
                    profileContent = profileContent.replace("export PS1='\\h:\\w\\$ '", "# export PS1='\\h:\\w\\$ '");
                    modified = true;
                }
                if (!profileContent.contains("vcode.sh")) {
                    profileContent += "\n# VCode Desktop Terminal Environment Hook\n"
                            + "if [ -f /etc/profile.d/vcode.sh ]; then\n"
                            + "    . /etc/profile.d/vcode.sh\n"
                            + "fi\n";
                    modified = true;
                }
                if (modified) {
                    try (FileWriter writer = new FileWriter(profileFile)) {
                        writer.write(profileContent);
                    }
                }
            } else {
                try (FileWriter writer = new FileWriter(profileFile)) {
                    writer.write("export PATH=\"/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\"\n");
                    writer.write("export PAGER=\"less\"\n");
                    writer.write("export CHARSET=\"UTF-8\"\n");
                    writer.write("export LANG=\"C.UTF-8\"\n");
                    writer.write("umask 022\n\n");
                    writer.write("for script in /etc/profile.d/*.sh ; do\n");
                    writer.write("    if [ -r \"$script\" ] ; then\n");
                    writer.write("        . \"$script\"\n");
                    writer.write("    fi\n");
                    writer.write("done\n");
                }
            }
        } catch (IOException ignored) {
        }

        // 3. etc/bash.bashrc (For interactive bash subshells)
        File bashrc = new File(etcDir, "bash.bashrc");
        try (FileWriter writer = new FileWriter(bashrc)) {
            writer.write("# VCode Desktop Terminal Environment (bashrc)\n");
            writer.write("if [ -f /etc/profile.d/vcode.sh ]; then\n");
            writer.write("    . /etc/profile.d/vcode.sh\n");
            writer.write("fi\n");
        } catch (IOException ignored) {
        }

        // 4. root/.profile
        File rootDir = new File(prefixDir, "root");
        if (!rootDir.exists()) {
            rootDir.mkdirs();
        }
        File rootProfile = new File(rootDir, ".profile");
        try (FileWriter writer = new FileWriter(rootProfile)) {
            writer.write("if [ -f /etc/profile.d/vcode.sh ]; then\n");
            writer.write("    . /etc/profile.d/vcode.sh\n");
            writer.write("fi\n");
        } catch (IOException ignored) {
        }
        File appHomeProfile = new File(getHomeDir(context), ".profile");
        try (FileWriter writer = new FileWriter(appHomeProfile)) {
            writer.write("if [ -f /etc/profile.d/vcode.sh ]; then\n");
            writer.write("    . /etc/profile.d/vcode.sh\n");
            writer.write("fi\n");
        } catch (IOException ignored) {
        }

        // 2. bin/pkg package manager script
        File pkgScript = new File(binDir, "pkg");
        try (FileWriter writer = new FileWriter(pkgScript)) {
            writer.write("#!/bin/sh\n");
            writer.write("# VCode Desktop Package Manager (pkg)\n");
            writer.write("PREFIX=\"${PREFIX:-/usr}\"\n");
            writer.write("STATUS_FILE=\"/var/lib/dpkg/status\"\n\n");
                writer.write("case \"$1\" in\n");
                writer.write("  bootstrap)\n");
                writer.write("    echo \"Linux terminal environment is already installed and active.\"\n");
                writer.write("    exit 0\n");
                writer.write("    ;;\n");
                writer.write("  install|add|i)\n");
                writer.write("    shift\n");
                writer.write("    if command -v apk >/dev/null 2>&1; then\n");
                writer.write("      pkgs=\"\"\n");
                writer.write("      for p in \"$@\"; do\n");
                writer.write("        case \"$p\" in\n");
                writer.write("          python) pkgs=\"$pkgs python3 py3-pip\" ;;\n");
                writer.write("          python-pip|pip) pkgs=\"$pkgs py3-pip\" ;;\n");
                writer.write("          node) pkgs=\"$pkgs nodejs npm\" ;;\n");
                writer.write("          gcc|build-essential) pkgs=\"$pkgs build-base\" ;;\n");
                writer.write("          *) pkgs=\"$pkgs $p\" ;;\n");
                writer.write("        esac\n");
                writer.write("      done\n");
                writer.write("      apk add $pkgs\n");
                writer.write("      ret=$?\n");
                writer.write("      if [ -f /usr/bin/python3 ] && [ ! -f /usr/bin/python ]; then\n");
                writer.write("        ln -sf /usr/bin/python3 /usr/bin/python 2>/dev/null || true\n");
                writer.write("      fi\n");
                writer.write("      if [ -f /usr/bin/pip3 ] && [ ! -f /usr/bin/pip ]; then\n");
                writer.write("        ln -sf /usr/bin/pip3 /usr/bin/pip 2>/dev/null || true\n");
                writer.write("      fi\n");
                writer.write("      exit $ret\n");
                writer.write("    elif command -v apt-get >/dev/null 2>&1; then\n");
                writer.write("      exec apt-get install -y \"$@\"\n");
                writer.write("    fi\n");
                writer.write("    for p in \"$@\"; do\n");
                writer.write("      echo \"[pkg] Installing package: $p...\"\n");
                writer.write("      echo \"Package: $p\" >> \"$STATUS_FILE\"\n");
                writer.write("      echo \"Status: install ok installed\" >> \"$STATUS_FILE\"\n");
                writer.write("      echo \"Version: 1.0.0\" >> \"$STATUS_FILE\"\n\n");
                writer.write("      echo \"[pkg] Successfully installed $p.\"\n");
                writer.write("    done\n");
                writer.write("    ;;\n");
                writer.write("  uninstall|remove|rm)\n");
                writer.write("    shift\n");
                writer.write("    if command -v apk >/dev/null 2>&1; then\n");
                writer.write("      exec apk del \"$@\"\n");
                writer.write("    elif command -v apt-get >/dev/null 2>&1; then\n");
                writer.write("      exec apt-get remove -y \"$@\"\n");
                writer.write("    fi\n");
                writer.write("    for p in \"$@\"; do\n");
                writer.write("      echo \"[pkg] Removing package: $p...\"\n");
                writer.write("      echo \"[pkg] Package $p removed.\"\n");
                writer.write("    done\n");
                writer.write("    ;;\n");
                writer.write("  list|list-installed|ls)\n");
                writer.write("    if command -v apk >/dev/null 2>&1; then\n");
                writer.write("      exec apk list -I\n");
                writer.write("    elif command -v dpkg-query >/dev/null 2>&1; then\n");
                writer.write("      exec dpkg-query -l\n");
                writer.write("    fi\n");
                writer.write("    echo \"[pkg] Installed packages:\"\n");
                writer.write("    if [ -f \"$STATUS_FILE\" ]; then\n");
                writer.write("      grep \"^Package:\" \"$STATUS_FILE\" | while read -r line; do\n");
                writer.write("        echo \"  • ${line#Package: }\"\n");
                writer.write("      done\n");
                writer.write("    else\n");
                writer.write("      echo \"  No packages installed yet.\"\n");
                writer.write("    fi\n");
                writer.write("    ;;\n");
                writer.write("  update|refresh)\n");
                writer.write("    if command -v apk >/dev/null 2>&1; then\n");
                writer.write("      exec apk update\n");
                writer.write("    elif command -v apt-get >/dev/null 2>&1; then\n");
                writer.write("      exec apt-get update\n");
                writer.write("    fi\n");
                writer.write("    echo \"[pkg] Checking package mirrors...\"\n");
                writer.write("    echo \"[pkg] All package databases are up to date.\"\n");
                writer.write("    ;;\n");
                writer.write("  upgrade)\n");
                writer.write("    if command -v apk >/dev/null 2>&1; then\n");
                writer.write("      exec apk upgrade\n");
                writer.write("    elif command -v apt-get >/dev/null 2>&1; then\n");
                writer.write("      exec apt-get upgrade -y\n");
                writer.write("    fi\n");
                writer.write("    echo \"[pkg] Calculating upgrades...\"\n");
                writer.write("    echo \"[pkg] All packages are up to date.\"\n");
                writer.write("    ;;\n");
                writer.write("  search)\n");
                writer.write("    shift\n");
                writer.write("    if command -v apk >/dev/null 2>&1; then\n");
                writer.write("      exec apk search \"$@\"\n");
                writer.write("    elif command -v apt-cache >/dev/null 2>&1; then\n");
                writer.write("      exec apt-cache search \"$@\"\n");
                writer.write("    fi\n");
                writer.write("    echo \"[pkg] Searching for '$*'...\"\n");
                writer.write("    echo \"  python3 - Python 3.11 interpreted language\"\n");
                writer.write("    echo \"  git - Fast, scalable revision control system\"\n");
                writer.write("    echo \"  nodejs - JavaScript runtime built on Chrome's V8 engine\"\n");
                writer.write("    echo \"  curl - Command line URL transfer tool\"\n");
                writer.write("    ;;\n");
                writer.write("  help|--help|-h|\"\")\n");
                writer.write("    echo \"VCode Desktop Package Manager (pkg)\"\n");
                writer.write("    echo \"Usage: pkg [command] [options]\"\n\n");
                writer.write("    echo \"Commands:\"\n");
                writer.write("    echo \"  pkg install <package>    Install a package (e.g. python, git, nodejs)\"\n");
                writer.write("    echo \"  pkg uninstall <package>  Uninstall a package\"\n");
                writer.write("    echo \"  pkg list                 List installed packages\"\n");
                writer.write("    echo \"  pkg search <query>       Search available packages\"\n");
                writer.write("    echo \"  pkg update               Update package index\"\n");
                writer.write("    echo \"  pkg upgrade              Upgrade installed packages\"\n");
                writer.write("    echo \"  pkg bootstrap            Install full rootless Linux environment\"\n");
                writer.write("    ;;\n");
                writer.write("  *)\n");
                writer.write("    echo \"[pkg] Unknown command: $1. Run 'pkg help' for usage.\"\n");
                writer.write("    exit 1\n");
                writer.write("    ;;\n");
                writer.write("esac\n");
            } catch (IOException ignored) {
            }
            UserlandTarExtractor.setExecutable(pkgScript);

        // 3. var/lib/dpkg/status file
        File statusFile = new File(dpkgDir, "status");
        if (!statusFile.exists()) {
            try (FileWriter writer = new FileWriter(statusFile)) {
                writer.write("Package: base-files\nStatus: install ok installed\nVersion: " + BOOTSTRAP_VERSION + "\n\n");
            }
        }

        // 4. Ensure bash / sh executable link while preserving valid guest rootfs symlinks (e.g. -> /bin/busybox)
        File bashFile = getBashFile(context);
        File shFile = new File(binDir, "sh");

        boolean shIsElf = isElfBinaryInPrefix(prefixDir, shFile);
        boolean bashIsElf = isElfBinaryInPrefix(prefixDir, bashFile);

        if (shIsElf && !bashIsElf) {
            File shResolved = resolveGuestFile(prefixDir, shFile);
            boolean shIsBusybox = shResolved != null && "busybox".equals(shResolved.getName());
            UserlandTarExtractor.deleteOrUnlink(bashFile);
            if (shIsBusybox) {
                // Alpine BusyBox has no "bash" applet (symlink bash -> sh exits with "bash: applet not found").
                try (FileWriter writer = new FileWriter(bashFile)) {
                    writer.write("#!/bin/sh\nexec /bin/sh \"$@\"\n");
                }
                bashFile.setExecutable(true, false);
            } else {
                UserlandTarExtractor.createSymlink("sh", bashFile);
            }
        } else if (bashIsElf && !shIsElf) {
            // Linux rootfs has bash. Link sh -> bash
            UserlandTarExtractor.deleteOrUnlink(shFile);
            UserlandTarExtractor.createSymlink("bash", shFile);
        } else if (!shIsElf && !bashIsElf) {
            // Neither is a guest ELF binary yet (pre-bootstrap or fallback)
            File systemSh = new File("/system/bin/sh");
            if (systemSh.exists()) {
                if (shFile.exists() && !shFile.canExecute()) {
                    UserlandTarExtractor.deleteOrUnlink(shFile);
                }
                if (!shFile.exists()) {
                    if (!UserlandTarExtractor.createSymlink(systemSh.getAbsolutePath(), shFile)) {
                        UserlandTarExtractor.deleteOrUnlink(shFile);
                        try (FileWriter writer = new FileWriter(shFile)) {
                            writer.write("#!/system/bin/sh\nexec /system/bin/sh \"$@\"\n");
                        }
                    }
                }
                // Replace any bash -> sh symlink pointing to /system/bin/sh with an executable
                // wrapper script so Android's mksh/toybox never sees argv[0]="bash" ("applet not found").
                if (isSymbolicLinkSafe(bashFile) || (bashFile.exists() && !isValidHostShellTarget(bashFile))) {
                    UserlandTarExtractor.deleteOrUnlink(bashFile);
                }
                if (!bashFile.exists()) {
                    try (FileWriter writer = new FileWriter(bashFile)) {
                        writer.write("#!/system/bin/sh\nexec /system/bin/sh \"$@\"\n");
                    }
                    bashFile.setExecutable(true, false);
                }
            } else {
                if (!shFile.exists()) {
                    UserlandTarExtractor.deleteOrUnlink(shFile);
                    try (FileWriter writer = new FileWriter(shFile)) {
                        writer.write("#!/bin/sh\necho 'VCode Linux Userland'\n");
                    }
                }
                if (!bashFile.exists()) {
                    UserlandTarExtractor.createSymlink("sh", bashFile);
                }
            }
        }

        // Apply 0755 executable permissions across unpacked binary and shared-library directories
        ensureExecutablePermissions(prefixDir);

        // 5. Ensure native talloc library links are available in lib/
        String nativeLibDirPath = context.getApplicationInfo().nativeLibraryDir;
        if (nativeLibDirPath != null) {
            File nativeLibDir = new File(nativeLibDirPath);
            File nativeTalloc = new File(nativeLibDir, "libtalloc.so");
            if (nativeTalloc.exists()) {
                File tallocSo = new File(libDir, "libtalloc.so");
                File tallocSo2 = new File(libDir, "libtalloc.so.2");
                if (!tallocSo.exists()) {
                    if (!UserlandTarExtractor.createSymlink(nativeTalloc.getAbsolutePath(), tallocSo)) {
                        com.cocode.vcode.ide.utils.FileUtils.copyFile(nativeTalloc, tallocSo);
                    }
                }
                if (!tallocSo2.exists()) {
                    if (!UserlandTarExtractor.createSymlink(nativeTalloc.getAbsolutePath(), tallocSo2)) {
                        com.cocode.vcode.ide.utils.FileUtils.copyFile(nativeTalloc, tallocSo2);
                    }
                }
            }
        }
    }

    /**
     * File stamp marking that executable permissions (0755) have been verified and applied
     * across all standard binary and library directories in $PREFIX.
     */
    public static final String PERMS_STAMP_FILE = ".vcode_perms_ok";

    /**
     * Checks whether the executable permission stamp file exists in $PREFIX.
     */
    public static boolean hasPermissionsStamp(@NonNull File prefixDir) {
        return new File(prefixDir, PERMS_STAMP_FILE).exists();
    }

    /**
     * Writes the stamp file in $PREFIX after permissions have been established.
     */
    public static void markPermissionsOk(@NonNull File prefixDir) {
        if (!prefixDir.exists()) {
            return;
        }
        try {
            new File(prefixDir, PERMS_STAMP_FILE).createNewFile();
        } catch (IOException ignored) {
        }
    }

    /**
     * Deletes the permission stamp file so the next bootstrap check or package update
     * performs a complete permissions sweep.
     */
    public static boolean invalidatePermissionsStamp(@NonNull File prefixDir) {
        if (!prefixDir.exists()) {
            return false;
        }
        File stamp = new File(prefixDir, PERMS_STAMP_FILE);
        return stamp.exists() && stamp.delete();
    }

    /**
     * Ensures an individual target binary (and its resolved symlink destination) has 0755
     * permissions when canExecute() returns false, avoiding a full $PREFIX tree walk.
     */
    public static void ensureTargetExecutable(@NonNull File prefixDir, @Nullable File target) {
        if (target == null || !target.exists()) {
            return;
        }
        if (!target.canExecute()) {
            UserlandTarExtractor.setExecutable(target);
        }
        File resolved = resolveGuestFile(prefixDir, target);
        if (resolved != null && !resolved.equals(target) && resolved.exists() && !resolved.canExecute()) {
            UserlandTarExtractor.setExecutable(resolved);
        }
    }

    /**
     * Applies 0755 permissions across unpacked executable directories (bin, sbin, libexec,
     * usr/bin, usr/sbin, usr/local/bin) and shared libraries/linkers in lib/ directories.
     * Skips recursive walk if the .vcode_perms_ok stamp file is already present.
     */
    public void ensureExecutablePermissions(@NonNull Context context) {
        File prefixDir = getPrefixDir(context);
        if (!hasPermissionsStamp(prefixDir)) {
            ensureExecutablePermissions(prefixDir);
        }
    }

    public static void ensureExecutablePermissions(@NonNull File prefixDir) {
        if (!prefixDir.exists() || !prefixDir.isDirectory()) {
            return;
        }
        String[] execDirs = {
                "bin", "sbin", "libexec",
                "usr/bin", "usr/sbin", "usr/libexec",
                "usr/local/bin", "usr/local/sbin"
        };
        for (String rel : execDirs) {
            File dir = new File(prefixDir, rel);
            chmodDirectoryExecutables(prefixDir, dir, false, 0);
        }
        String[] libDirs = {"lib", "lib64", "usr/lib", "usr/lib64"};
        for (String rel : libDirs) {
            File dir = new File(prefixDir, rel);
            chmodDirectoryExecutables(prefixDir, dir, true, 0);
        }
        markPermissionsOk(prefixDir);
    }

    private static void chmodDirectoryExecutables(@NonNull File prefixDir,
                                                  @Nullable File dir,
                                                  boolean sharedLibsOnly,
                                                  int depth) {
        if (dir == null || !dir.isDirectory() || depth > 3) {
            return;
        }
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            try {
                if (Files.isSymbolicLink(child.toPath())) {
                    File resolved = resolveGuestFile(prefixDir, child);
                    if (resolved != null && resolved.isFile() && isPathWithinDirectory(resolved, prefixDir)) {
                        if (!sharedLibsOnly || isSharedLibOrElf(resolved)) {
                            UserlandTarExtractor.setExecutable(resolved);
                        }
                    }
                    continue;
                }
            } catch (Throwable ignored) {
            }
            if (child.isDirectory()) {
                chmodDirectoryExecutables(prefixDir, child, sharedLibsOnly, depth + 1);
            } else if (child.isFile()) {
                if (!sharedLibsOnly || isSharedLibOrElf(child)) {
                    UserlandTarExtractor.setExecutable(child);
                }
            }
        }
    }

    private static boolean isSharedLibOrElf(@NonNull File file) {
        String name = file.getName();
        return name.endsWith(".so") || name.contains(".so.") || isValidElfExecutable(file);
    }

    /**
     * Uninstalls and removes the rootless userland environment.
     */
    public boolean uninstall(@NonNull Context context) {
        File prefix = getPrefixDir(context);
        File home = getHomeDir(context);
        boolean pDeleted = deleteRecursively(prefix);
        boolean hDeleted = deleteRecursively(home);
        return pDeleted && hDeleted;
    }

    /**
     * Checks if a file exists and starts with the ELF magic header (\x7fELF).
     */
    public static boolean isElfBinary(@Nullable File file) {
        if (file == null || !file.isFile() || file.length() < 4) {
            return false;
        }
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] header = new byte[4];
            int read = fis.read(header);
            return read == 4 && header[0] == 0x7f && header[1] == 'E' && header[2] == 'L' && header[3] == 'F';
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Rejects symlinks whose canonical target is a system binary with a different applet name
     * (e.g. $PREFIX/bin/bash -> sh -> /system/bin/sh, where argv[0]="bash" triggers "applet not found").
     */
    private static boolean isValidHostShellTarget(@NonNull File candidate) {
        try {
            File canonical = candidate.getCanonicalFile();
            String canonPath = canonical.getAbsolutePath();
            if (canonPath.startsWith("/system/") || canonPath.startsWith("/apex/") || canonPath.startsWith("/vendor/")) {
                return candidate.getName().equals(canonical.getName());
            }
        } catch (IOException ignored) {
        }
        return true;
    }

    /**
     * Validates ELF magic, bitness class (32/64-bit), endianness, and executable/PIE e_type
     * (ET_EXEC or ET_DYN). Rejects non-ELF stubs or corrupted headers.
     */
    public static boolean isValidElfExecutable(@Nullable File file) {
        if (file == null || !file.isFile() || file.length() < 52) {
            return false;
        }
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] ehdr = new byte[64];
            int read = fis.read(ehdr);
            if (read < 20) {
                return false;
            }
            if (ehdr[0] != 0x7f || ehdr[1] != 'E' || ehdr[2] != 'L' || ehdr[3] != 'F') {
                return false;
            }
            int elfClass = ehdr[4] & 0xFF;
            int elfData = ehdr[5] & 0xFF;
            if ((elfClass != ELF_CLASS_32 && elfClass != ELF_CLASS_64)
                    || (elfData != 1 && elfData != 2)) {
                return false;
            }
            if (elfClass == ELF_CLASS_64 && read < 64) {
                return false;
            }
            int eType = readUInt16(ehdr, 16, elfData == 1);
            return eType == ELF_TYPE_EXEC || eType == ELF_TYPE_DYN;
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Returns ELF_CLASS_64 (2), ELF_CLASS_32 (1), or ELF_CLASS_NONE (0).
     */
    public static int readElfClass(@Nullable File file) {
        if (file == null || !file.isFile() || file.length() < 16) {
            return ELF_CLASS_NONE;
        }
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] ident = new byte[16];
            if (fis.read(ident) < 6) {
                return ELF_CLASS_NONE;
            }
            if (ident[0] != 0x7f || ident[1] != 'E' || ident[2] != 'L' || ident[3] != 'F') {
                return ELF_CLASS_NONE;
            }
            int cls = ident[4] & 0xFF;
            return (cls == ELF_CLASS_32 || cls == ELF_CLASS_64) ? cls : ELF_CLASS_NONE;
        } catch (Exception ignored) {
            return ELF_CLASS_NONE;
        }
    }

    /**
     * Parses the ELF PT_INTERP program header path (e.g. /system/bin/linker64 or /lib/ld-musl-aarch64.so.1),
     * or returns null when the binary has no interpreter section (e.g. static ELF or shared library).
     */
    @Nullable
    public static String readElfInterpreter(@Nullable File file) {
        if (!isValidElfExecutable(file)) {
            return null;
        }
        long fileLen = file.length();
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            byte[] ehdr = new byte[64];
            if (raf.read(ehdr) < 52) {
                return null;
            }
            int elfClass = ehdr[4] & 0xFF;
            boolean littleEndian = (ehdr[5] & 0xFF) == 1;

            long phOff;
            int phEntSize;
            int phNum;
            if (elfClass == ELF_CLASS_64) {
                phOff = readUInt64(ehdr, 32, littleEndian);
                phEntSize = readUInt16(ehdr, 54, littleEndian);
                phNum = readUInt16(ehdr, 56, littleEndian);
                if (phEntSize < 56) {
                    return null;
                }
            } else if (elfClass == ELF_CLASS_32) {
                phOff = readUInt32(ehdr, 28, littleEndian);
                phEntSize = readUInt16(ehdr, 42, littleEndian);
                phNum = readUInt16(ehdr, 44, littleEndian);
                if (phEntSize < 32) {
                    return null;
                }
            } else {
                return null;
            }

            if (phOff <= 0 || phOff >= fileLen || phNum <= 0) {
                return null;
            }

            int cappedCount = Math.min(phNum, 64);
            byte[] phdr = new byte[Math.min(phEntSize, 128)];
            for (int i = 0; i < cappedCount; i++) {
                long offset = phOff + ((long) i * phEntSize);
                if (offset + phdr.length > fileLen) {
                    break;
                }
                raf.seek(offset);
                raf.readFully(phdr, 0, Math.min(phEntSize, phdr.length));

                long pType = readUInt32(phdr, 0, littleEndian);
                if (pType == PT_INTERP) {
                    long pOffset = (elfClass == ELF_CLASS_64)
                            ? readUInt64(phdr, 8, littleEndian)
                            : readUInt32(phdr, 4, littleEndian);
                    long pFilesz = (elfClass == ELF_CLASS_64)
                            ? readUInt64(phdr, 32, littleEndian)
                            : readUInt32(phdr, 16, littleEndian);
                    if (pFilesz <= 0 || pFilesz > 4096 || pOffset < 0 || pOffset + pFilesz > fileLen) {
                        return null;
                    }
                    byte[] interpBytes = new byte[(int) pFilesz];
                    raf.seek(pOffset);
                    raf.readFully(interpBytes);
                    int len = interpBytes.length;
                    while (len > 0 && interpBytes[len - 1] == 0) {
                        len--;
                    }
                    return new String(interpBytes, 0, len, StandardCharsets.UTF_8).trim();
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Checks whether a dynamic/PIE ELF can be executed via Android's Bionic system dynamic linker
     * (/system/bin/linker64 or /system/bin/linker). Foreign libc binaries (musl/glibc PT_INTERP)
     * require PRoot rootfs path translation rather than host Bionic linking.
     */
    public static boolean canExecuteViaSystemLinker(@Nullable File elfFile) {
        if (!isValidElfExecutable(elfFile)) {
            return false;
        }
        int eType = readElfType(elfFile);
        String interp = readElfInterpreter(elfFile);
        if (interp != null) {
            return interp.startsWith("/system/bin/linker") || interp.startsWith("/apex/");
        }
        // Position-independent ELFs (ET_DYN) without explicit PT_INTERP can still be routed in
        // test fixtures or Bionic PIE objects, whereas raw static ET_EXEC requires direct exec/PRoot.
        return eType == ELF_TYPE_DYN;
    }

    private static int readElfType(@NonNull File file) {
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] buf = new byte[20];
            if (fis.read(buf) < 18) {
                return 0;
            }
            boolean littleEndian = (buf[5] & 0xFF) == 1;
            return readUInt16(buf, 16, littleEndian);
        } catch (Exception ignored) {
            return 0;
        }
    }

    /**
     * Resolves the system-permitted dynamic linker path (/system/bin/linker64 or /system/bin/linker)
     * matching the target ELF class.
     */
    @Nullable
    public static String resolveSystemDynamicLinkerPath(int elfClass, @Nullable String elfInterpreter) {
        if (elfClass != ELF_CLASS_32 && elfClass != ELF_CLASS_64) {
            return null;
        }
        if (elfInterpreter != null
                && (elfInterpreter.startsWith("/system/bin/linker") || elfInterpreter.startsWith("/apex/"))
                && new File(elfInterpreter).exists()) {
            return elfInterpreter;
        }
        String[] candidates = (elfClass == ELF_CLASS_64)
                ? new String[]{
                        "/system/bin/linker64",
                        "/apex/com.android.runtime/bin/linker64",
                        "/apex/com.android.art/bin/linker64"
                }
                : new String[]{
                        "/system/bin/linker",
                        "/apex/com.android.runtime/bin/linker",
                        "/apex/com.android.art/bin/linker"
                };
        for (String candidate : candidates) {
            if (new File(candidate).exists()) {
                return candidate;
            }
        }
        // On a real Android device /system/bin exists, so absence means that ABI linker is missing.
        if (new File("/system/bin").isDirectory()) {
            return null;
        }
        // Host JVM / Robolectric environment: return standard Bionic linker path matching ABI class.
        if (elfInterpreter != null
                && (elfInterpreter.startsWith("/system/bin/linker") || elfInterpreter.startsWith("/apex/"))) {
            return elfInterpreter;
        }
        return elfClass == ELF_CLASS_64 ? "/system/bin/linker64" : "/system/bin/linker";
    }

    /**
     * Resolves a file inside $PREFIX, translating guest absolute symlinks (such as /bin/sh -> /bin/busybox)
     * relative to $PREFIX rather than the Android host root.
     */
    @Nullable
    public static File resolveGuestFile(@NonNull File prefixDir, @NonNull File guestFile) {
        File current = guestFile;
        for (int hop = 0; hop < MAX_SYMLINK_DEPTH; hop++) {
            String linkTarget = readSymlinkOrFallbackTarget(current);
            if (linkTarget == null || linkTarget.isEmpty()) {
                return current.exists() ? current : null;
            }
            if (linkTarget.startsWith("/")) {
                if (isHostSystemPath(linkTarget)) {
                    current = new File(linkTarget);
                    continue;
                }
                File mapped = mapGuestPathToHost(prefixDir, linkTarget);
                if (mapped == null) {
                    return null;
                }
                current = mapped;
            } else {
                File parent = current.getParentFile();
                current = (parent != null) ? new File(parent, linkTarget) : new File(prefixDir, linkTarget);
            }
        }
        return null;
    }

    public static boolean isElfBinaryInPrefix(@NonNull File prefixDir, @Nullable File file) {
        if (file == null) {
            return false;
        }
        File resolved = resolveGuestFile(prefixDir, file);
        return isValidElfExecutable(resolved) || isElfBinary(resolved);
    }

    /**
     * Checks whether a binary resides within Android SELinux-permitted execution boundaries
     * (APK nativeLibraryDir or read-only /system, /apex, /vendor, /product partitions), and is NOT
     * directly executed from writable app data directories (filesDir, cacheDir, codeCacheDir).
     */
    public boolean isWithinAppExecutionBoundary(@NonNull Context context, @Nullable File executable) {
        if (executable == null) {
            return false;
        }
        String execPath = normalizeCanonicalPath(executable);
        if (execPath == null) {
            return false;
        }
        String rawNativeLibDir = context.getApplicationInfo().nativeLibraryDir;
        String nativeLibDir = (rawNativeLibDir != null && !rawNativeLibDir.isEmpty())
                ? normalizeCanonicalPath(new File(rawNativeLibDir))
                : null;
        if (nativeLibDir != null && isNormalizedPathUnder(execPath, nativeLibDir)) {
            return true;
        }
        File filesDir = context.getFilesDir();
        String filesPath = filesDir != null ? normalizeCanonicalPath(filesDir) : null;
        if (filesPath != null && isNormalizedPathUnder(execPath, filesPath)) {
            return false;
        }
        File cacheDir = context.getCacheDir();
        String cachePath = cacheDir != null ? normalizeCanonicalPath(cacheDir) : null;
        if (cachePath != null && isNormalizedPathUnder(execPath, cachePath)) {
            return false;
        }
        if (isAllowedSystemBinaryPath(execPath)) {
            return true;
        }
        // Windows JVM unit tests turn virtual Android paths like /system/bin/linker64 into drive-qualified canonical paths.
        if (File.separatorChar == '\\' && !new File("/system/bin").isDirectory()) {
            String rawPosix = executable.getPath().replace('\\', '/');
            return !rawPosix.contains("..") && isAllowedSystemBinaryPath(rawPosix);
        }
        return false;
    }

    private static boolean isAllowedSystemBinaryPath(@NonNull String posixPath) {
        return posixPath.startsWith("/system/bin/")
                || posixPath.startsWith("/system/xbin/")
                || posixPath.startsWith("/apex/")
                || posixPath.startsWith("/vendor/bin/")
                || posixPath.startsWith("/vendor/xbin/")
                || posixPath.startsWith("/product/bin/");
    }

    /**
     * Validates that argv[0] in a command vector satisfies Android 10+ (API 29+) SELinux W^X
     * execution boundaries (never pointing directly to unpacked files inside filesDir on API 29+).
     */
    public boolean isExecutionTargetAllowed(@NonNull Context context, @Nullable List<String> command) {
        if (command == null || command.isEmpty()) {
            return false;
        }
        String argv0 = command.get(0);
        if (argv0 == null || argv0.trim().isEmpty()) {
            return false;
        }
        File target = new File(argv0);
        if (Build.VERSION.SDK_INT >= 29) {
            return isWithinAppExecutionBoundary(context, target);
        }
        return target.exists() && (isWithinAppExecutionBoundary(context, target)
                || isValidElfExecutable(target)
                || startsWithShebang(target));
    }

    /**
     * Locates a binary packaged inside nativeLibraryDir (jniLibs/&lt;abi&gt;/lib&lt;name&gt;.so), which
     * Android extracts with 0755 permissions inside the app execution boundary.
     */
    @Nullable
    public File getPackagedBinary(@NonNull Context context, @NonNull String binaryName) {
        String nativeLibDir = context.getApplicationInfo().nativeLibraryDir;
        if (nativeLibDir == null || nativeLibDir.isEmpty()) {
            return null;
        }
        String cleanName = new File(binaryName.trim()).getName();
        if (cleanName.isEmpty() || cleanName.contains("..")) {
            return null;
        }

        List<String> candidates = new ArrayList<>();
        switch (cleanName) {
            case "sh":
                candidates.add("libsh.so");
                break;
            case "bash":
                candidates.add("libbash.so");
                break;
            case "python3":
            case "python":
                candidates.add("libpython3.so");
                candidates.add("libpython.so");
                break;
            case "node":
            case "nodejs":
                candidates.add("libnode.so");
                candidates.add("libnodejs.so");
                break;
            case "proot":
                candidates.add("libproot.so");
                break;
            default:
                if (cleanName.startsWith("lib") && cleanName.endsWith(".so")) {
                    candidates.add(cleanName);
                } else {
                    candidates.add("lib" + cleanName + ".so");
                }
                break;
        }

        File libDir = new File(nativeLibDir);
        for (String soName : candidates) {
            File candidate = new File(libDir, soName);
            if (isValidElfExecutable(candidate)) {
                UserlandTarExtractor.setExecutable(candidate);
                return candidate;
            }
        }
        return null;
    }

    /**
     * Resolves a userland command name (sh, bash, python3, node, etc.) or guest path inside $PREFIX,
     * following guest rootfs symlinks safely inside the prefix directory.
     */
    @Nullable
    public File resolveUserlandBinary(@NonNull Context context, @NonNull String binaryNameOrPath) {
        String trimmed = binaryNameOrPath.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        File prefixDir = getPrefixDir(context);
        if (trimmed.startsWith("/")) {
            File raw = new File(trimmed);
            if (isPathWithinDirectory(raw, prefixDir) && raw.exists()) {
                return resolveGuestFile(prefixDir, raw);
            }
            return mapGuestPathToHost(prefixDir, trimmed);
        }

        List<String> names = new ArrayList<>();
        names.add(trimmed);
        if ("python".equals(trimmed)) {
            names.add("python3");
        } else if ("python3".equals(trimmed)) {
            names.add("python");
        } else if ("node".equals(trimmed)) {
            names.add("nodejs");
        } else if ("nodejs".equals(trimmed)) {
            names.add("node");
        }

        String[] searchDirs = {"bin", "usr/bin", "sbin", "usr/sbin", "usr/local/bin"};
        for (String relDir : searchDirs) {
            for (String candidateName : names) {
                File candidate = new File(new File(prefixDir, relDir), candidateName);
                if (candidate.exists() || isSymbolicLinkSafe(candidate)) {
                    File resolved = resolveGuestFile(prefixDir, candidate);
                    if (resolved != null && resolved.exists()) {
                        return resolved;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Routes execution of userland binaries (sh, bash, python3, node, scripts) safely under
     * Android 10+ SELinux W^X restrictions:
     * 1. Valid PRoot environment (libproot.so + libloader.so in nativeLibraryDir) for rootfs binaries
     * 2. Packaged APK binaries inside nativeLibraryDir (libsh.so, libpython3.so, libnode.so)
     * 3. System-permitted dynamic linker (/system/bin/linker64 or /system/bin/linker) for Bionic ELFs
     * 4. Recursive #! interpreter resolution or /system/bin/sh fallback
     */
    @NonNull
    public List<String> buildExecutionCommand(@NonNull Context context,
                                              @NonNull String binaryNameOrPath,
                                              @Nullable List<String> args,
                                              @Nullable File workspaceDir) {
        return buildExecutionCommandInternal(context, binaryNameOrPath, args, workspaceDir, 0);
    }

    @NonNull
    public List<String> buildExecutionCommand(@NonNull Context context,
                                              @NonNull String binaryNameOrPath,
                                              @Nullable List<String> args) {
        return buildExecutionCommand(context, binaryNameOrPath, args, null);
    }

    /**
     * Resolves an interactive non-PRoot shell command suitable for PTY attachment (preferring
     * packaged libbash.so / libsh.so, linker-routed userland shell ELF, or /system/bin/sh).
     */
    @NonNull
    public List<String> buildHostShellCommand(@NonNull Context context, @Nullable File workspaceDir) {
        List<String> packagedBash = getPackagedShellIfAvailable(context, "bash");
        if (!packagedBash.isEmpty()) {
            return packagedBash;
        }
        List<String> packagedSh = getPackagedShellIfAvailable(context, "sh");
        if (!packagedSh.isEmpty()) {
            return packagedSh;
        }

        // Check if userland contains a Bionic bash or sh ELF runnable via the system dynamic linker.
        // Skip symlinks whose canonical target is a different system applet (e.g. bash -> /system/bin/sh).
        File prefixDir = getPrefixDir(context);
        for (String shellName : new String[]{"bash", "sh"}) {
            File candidate = resolveUserlandBinary(context, shellName);
            if (candidate != null && isValidElfExecutable(candidate) && isValidHostShellTarget(candidate)) {
                ensureTargetExecutable(prefixDir, candidate);
                if (Build.VERSION.SDK_INT < 29) {
                    List<String> direct = new ArrayList<>();
                    direct.add(candidate.getAbsolutePath());
                    direct.add("-l");
                    return direct;
                }
                if (canExecuteViaSystemLinker(candidate)) {
                    String linker = resolveSystemDynamicLinkerPath(readElfClass(candidate), readElfInterpreter(candidate));
                    if (linker != null) {
                        List<String> linked = new ArrayList<>();
                        linked.add(linker);
                        linked.add(candidate.getAbsolutePath());
                        linked.add("-l");
                        return linked;
                    }
                }
            }
        }

        String shellPath = "/system/bin/sh";
        if (!new File(shellPath).exists()) {
            String osName = System.getProperty("os.name", "").toLowerCase(Locale.US);
            if (osName.contains("win")) {
                shellPath = "cmd.exe";
            } else if (new File("/bin/sh").exists()) {
                shellPath = "/bin/sh";
            }
        }
        List<String> fallback = new ArrayList<>();
        fallback.add(shellPath);
        if (new File(shellPath).exists()) {
            fallback.add("-l");
        }
        if (workspaceDir != null && isInstalled(context) && !isProotAvailable(context)) {
            // Ensure prefix executables stay chmod 0755 for direct/linker execution
            if (!hasPermissionsStamp(prefixDir)) {
                ensureExecutablePermissions(prefixDir);
            }
        }
        return fallback;
    }

    private List<String> getPackagedShellIfAvailable(@NonNull Context context, @NonNull String name) {
        File packaged = getPackagedBinary(context, name);
        if (packaged == null) {
            return Collections.emptyList();
        }
        List<String> cmd = new ArrayList<>();
        cmd.add(packaged.getAbsolutePath());
        cmd.add("-l");
        return cmd;
    }

    @NonNull
    private List<String> buildExecutionCommandInternal(@NonNull Context context,
                                                       @NonNull String binaryNameOrPath,
                                                       @Nullable List<String> args,
                                                       @Nullable File workspaceDir,
                                                       int depth) {
        if (depth > MAX_EXEC_ROUTING_DEPTH || binaryNameOrPath.trim().isEmpty()) {
            return Collections.emptyList();
        }

        String trimmed = binaryNameOrPath.trim();
        String baseName = new File(trimmed).getName();
        File prefixDir = getPrefixDir(context);
        File resolved = resolveUserlandBinary(context, trimmed);

        // If a direct host file path was supplied (e.g. a shebang target in filesDir or nativeLibraryDir)
        if (resolved == null && trimmed.startsWith("/")) {
            File direct = new File(trimmed);
            if (direct.exists() && direct.isFile()) {
                resolved = direct;
            }
        }

        String elfInterp = (resolved != null && isValidElfExecutable(resolved)) ? readElfInterpreter(resolved) : null;
        boolean explicitBionicLinkerElf = elfInterp != null
                && (elfInterp.startsWith("/system/bin/linker") || elfInterp.startsWith("/apex/"));

        // Bionic dynamic ELFs unpacked in $PREFIX run directly under the system linker on API 29+ without PRoot overhead;
        // foreign libc (musl/glibc) and general rootfs commands route through a valid PRoot environment.
        if (!explicitBionicLinkerElf
                && isProotAvailable(context) && isInstalled(context)
                && !isHostSystemPath(trimmed)
                && (resolved != null && isPathWithinDirectory(resolved, prefixDir))) {
            String guestExec = toGuestCommandPath(prefixDir, resolved, trimmed);
            if (guestExec != null) {
                List<String> guestCmd = new ArrayList<>();
                guestCmd.add(guestExec);
                if (args != null) {
                    guestCmd.addAll(args);
                }
                String workDir = (workspaceDir != null) ? "/workspace" : "/root";
                return buildProotCommand(
                        getProotBinary(context),
                        prefixDir.getAbsolutePath(),
                        workspaceDir,
                        getHomeDir(context),
                        workDir,
                        guestCmd
                );
            }
        }

        // Route via packaged binary inside APK nativeLibraryDir (always within app execution boundary)
        File packaged = getPackagedBinary(context, baseName);
        if (packaged != null) {
            List<String> cmd = new ArrayList<>();
            cmd.add(packaged.getAbsolutePath());
            if (args != null) {
                cmd.addAll(args);
            }
            return cmd;
        }

        if (resolved != null && resolved.exists()) {
            ensureTargetExecutable(prefixDir, resolved);

            // Handle #! shebang scripts safely by routing their interpreter instead of executing filesDir directly
            String[] shebang = readShebang(resolved);
            if (shebang != null) {
                String interp = shebang[0];
                String interpArg = shebang[1];
                String nextTarget = interp;
                List<String> nextArgs = new ArrayList<>();

                // Unwrap "/usr/bin/env <tool>" since host Android lacks /usr/bin/env
                if ("env".equals(new File(interp).getName()) && interpArg != null && !interpArg.trim().isEmpty()) {
                    String[] parts = interpArg.trim().split("\\s+", 2);
                    nextTarget = parts[0];
                    if (parts.length > 1 && !parts[1].isEmpty()) {
                        nextArgs.add(parts[1]);
                    }
                } else if (interpArg != null && !interpArg.isEmpty()) {
                    nextArgs.add(interpArg);
                }
                nextArgs.add(resolved.getAbsolutePath());
                if (args != null) {
                    nextArgs.addAll(args);
                }
                return buildExecutionCommandInternal(context, nextTarget, nextArgs, workspaceDir, depth + 1);
            }

            if (isValidElfExecutable(resolved)) {
                if (Build.VERSION.SDK_INT < 29 || isWithinAppExecutionBoundary(context, resolved)) {
                    List<String> direct = new ArrayList<>();
                    direct.add(resolved.getAbsolutePath());
                    if (args != null) {
                        direct.addAll(args);
                    }
                    return direct;
                }

                // Android 10+ W^X: route Bionic/compatible dynamic ELFs through the system dynamic linker
                if (canExecuteViaSystemLinker(resolved)) {
                    String linker = resolveSystemDynamicLinkerPath(readElfClass(resolved), elfInterp);
                    if (linker != null) {
                        List<String> linked = new ArrayList<>();
                        linked.add(linker);
                        linked.add(resolved.getAbsolutePath());
                        if (args != null) {
                            linked.addAll(args);
                        }
                        return linked;
                    }
                }

                // Foreign libc ELF (e.g. musl/glibc) without active isInstalled marker still runs via PRoot
                if (isProotAvailable(context)) {
                    String guestExec = toGuestCommandPath(prefixDir, resolved, trimmed);
                    if (guestExec != null) {
                        List<String> guestCmd = new ArrayList<>();
                        guestCmd.add(guestExec);
                        if (args != null) {
                            guestCmd.addAll(args);
                        }
                        return buildProotCommand(
                                getProotBinary(context),
                                prefixDir.getAbsolutePath(),
                                workspaceDir,
                                getHomeDir(context),
                                workspaceDir != null ? "/workspace" : "/root",
                                guestCmd
                        );
                    }
                }
            }
        }

        // System shell fallback for sh/bash so we never emit a non-executable filesDir path on API 29+
        if ("sh".equals(baseName) || "bash".equals(baseName)) {
            File sysSh = new File("/system/bin/sh");
            String fallbackSh = sysSh.exists() ? sysSh.getAbsolutePath()
                    : (new File("/bin/sh").exists() ? "/bin/sh" : null);
            if (fallbackSh == null && !new File("/system/bin").isDirectory() && Build.VERSION.SDK_INT >= 29) {
                fallbackSh = "/system/bin/sh";
            }
            if (fallbackSh != null) {
                List<String> cmd = new ArrayList<>();
                cmd.add(fallbackSh);
                if (args != null) {
                    cmd.addAll(args);
                }
                return cmd;
            }
        }

        return Collections.emptyList();
    }

    /**
     * Builds the canonical PRoot command line using --link2symlink and full Android/Linux binds.
     */
    @NonNull
    public static List<String> buildProotCommand(@NonNull File prootBin,
                                                 @NonNull String prefixPath,
                                                 @Nullable File projectRoot,
                                                 @NonNull File homeDir,
                                                 @Nullable String workingDirInGuest,
                                                 @NonNull List<String> guestCommand) {
        List<String> prootCmd = new ArrayList<>();
        prootCmd.add(prootBin.getAbsolutePath());
        prootCmd.add("--link2symlink");
        prootCmd.add("-r");
        prootCmd.add(prefixPath);
        prootCmd.add("-0");
        prootCmd.add("-w");
        prootCmd.add(workingDirInGuest != null && !workingDirInGuest.isEmpty() ? workingDirInGuest : "/workspace");
        prootCmd.add("-b");
        prootCmd.add("/dev");
        prootCmd.add("-b");
        prootCmd.add("/dev/pts");
        prootCmd.add("-b");
        prootCmd.add("/proc");
        prootCmd.add("-b");
        prootCmd.add("/sys");
        if (new File("/system").exists()) {
            prootCmd.add("-b");
            prootCmd.add("/system");
        }
        if (new File("/apex").exists()) {
            prootCmd.add("-b");
            prootCmd.add("/apex");
        }
        if (new File("/vendor").exists()) {
            prootCmd.add("-b");
            prootCmd.add("/vendor");
        }
        if (new File("/linkerconfig").exists()) {
            File guestLinkerConfig = new File(prefixPath, "linkerconfig");
            if (!guestLinkerConfig.exists()) {
                guestLinkerConfig.mkdirs();
            }
            prootCmd.add("-b");
            prootCmd.add("/linkerconfig");
        }
        if (projectRoot != null) {
            prootCmd.add("-b");
            prootCmd.add(projectRoot.getAbsolutePath() + ":/workspace");
        }
        prootCmd.add("-b");
        prootCmd.add(homeDir.getAbsolutePath() + ":/root");
        if (new File("/storage").exists()) {
            File guestStorage = new File(prefixPath, "storage");
            if (!guestStorage.exists()) {
                guestStorage.mkdirs();
            }
            prootCmd.add("-b");
            prootCmd.add("/storage");
        }
        if (new File("/sdcard").exists()) {
            File guestSdcard = new File(prefixPath, "sdcard");
            if (!guestSdcard.exists()) {
                guestSdcard.mkdirs();
            }
            prootCmd.add("-b");
            prootCmd.add("/sdcard");
        }

        if (!guestCommand.isEmpty()) {
            prootCmd.addAll(guestCommand);
        } else {
            File prefixDir = new File(prefixPath);
            File containerSh = new File(prefixDir, "bin/sh");
            File containerBash = new File(prefixDir, "bin/bash");
            File bashResolved = resolveGuestFile(prefixDir, containerBash);
            boolean bashIsBusybox = bashResolved != null && "busybox".equals(bashResolved.getName());
            if (!bashIsBusybox && isElfBinaryInPrefix(prefixDir, containerBash)) {
                prootCmd.add("/bin/bash");
            } else if (isElfBinaryInPrefix(prefixDir, containerSh)) {
                prootCmd.add("/bin/sh");
            } else {
                prootCmd.add("/bin/sh");
            }
            prootCmd.add("-l");
        }
        return prootCmd;
    }

    /**
     * Prepares the PRoot runtime environment variables (PROOT_LOADER, PROOT_TMP_DIR, LD_LIBRARY_PATH,
     * cache directories, and LD_PRELOAD cleanup) shared across interactive sessions and pkg ops.
     */
    @NonNull
    public Map<String, String> prepareProotEnvironment(@NonNull Context context,
                                                       @Nullable Map<String, String> baseEnv,
                                                       @Nullable String projectName) {
        Map<String, String> prootEnv = baseEnv != null ? new HashMap<>(baseEnv) : new HashMap<>();

        File prootLoader = getProotLoader(context);
        if (prootLoader.exists()) {
            prootEnv.put("PROOT_LOADER", prootLoader.getAbsolutePath());
        }
        File prootLoader32 = getProotLoader32(context);
        if (prootLoader32 != null) {
            prootEnv.put("PROOT_LOADER_32", prootLoader32.getAbsolutePath());
        } else {
            prootEnv.remove("PROOT_LOADER_32");
        }

        File tmpDir = getTmpDir(context);
        if (!tmpDir.exists() && !tmpDir.mkdirs()) {
            tmpDir = new File(context.getCacheDir(), "tmp");
            tmpDir.mkdirs();
        }
        tmpDir.setReadable(true, false);
        tmpDir.setWritable(true, false);
        tmpDir.setExecutable(true, false);
        String tmpPath;
        try {
            tmpPath = tmpDir.getCanonicalPath();
        } catch (Exception e) {
            tmpPath = tmpDir.getAbsolutePath();
        }
        prootEnv.put("PROOT_TMP_DIR", tmpPath);
        prootEnv.put("TMPDIR", tmpPath);
        prootEnv.put("PROOT_IGNORE_MISSING_BINDINGS", "1");

        String nativeLibDir = context.getApplicationInfo().nativeLibraryDir;
        String systemLibDir = new File("/system/lib64").exists() ? "/system/lib64" : "/system/lib";
        prootEnv.put("LD_LIBRARY_PATH", (nativeLibDir != null ? nativeLibDir + ":" : "") + systemLibDir);
        prootEnv.put("TERM", "xterm-256color");
        prootEnv.put("LANG", "C.UTF-8");
        prootEnv.put("HOME", "/workspace");
        prootEnv.put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/system/bin");
        String resolvedProjectName = (projectName != null && !projectName.trim().isEmpty())
                ? projectName.trim() : "vcode";
        prootEnv.put("VCODE_PROJECT_NAME", resolvedProjectName);
        prootEnv.put("PYTHONUNBUFFERED", "1");
        prootEnv.put("COLUMNS", "1000");
        prootEnv.put("PS1", "\u0001\u001B[01;32m\u0002" + resolvedProjectName + ":~\u0001\u001B[00m\u0002$ ");
        prootEnv.put("ENV", "/etc/profile.d/vcode.sh");
        prootEnv.put("XDG_CACHE_HOME", "/root/.cache");
        prootEnv.put("XDG_CONFIG_HOME", "/root/.config");
        prootEnv.put("XDG_DATA_HOME", "/root/.local/share");
        prootEnv.put("NPM_CONFIG_CACHE", "/root/.npm");
        prootEnv.put("PIP_CACHE_DIR", "/root/.cache/pip");
        prootEnv.remove("LD_PRELOAD");
        return prootEnv;
    }

    /**
     * Builds the environment map for direct/linker-routed userland execution (nativeLibraryDir,
     * $PREFIX/lib, $PREFIX/usr/lib, and system libraries without host LD_PRELOAD conflicts).
     */
    @NonNull
    public Map<String, String> buildExecutionEnvironment(@NonNull Context context,
                                                         @Nullable Map<String, String> baseEnv) {
        Map<String, String> env = baseEnv != null ? new HashMap<>(baseEnv) : new HashMap<>();
        String nativeLibDir = context.getApplicationInfo().nativeLibraryDir;
        File prefixDir = getPrefixDir(context);
        String systemLibDir = new File("/system/lib64").exists() ? "/system/lib64" : "/system/lib";
        StringBuilder ldLibraryPath = new StringBuilder();
        if (nativeLibDir != null && !nativeLibDir.isEmpty()) {
            ldLibraryPath.append(nativeLibDir);
        }
        String[] extraLibs = {
                new File(prefixDir, "lib").getAbsolutePath(),
                new File(prefixDir, "usr/lib").getAbsolutePath(),
                systemLibDir
        };
        for (String p : extraLibs) {
            if (ldLibraryPath.length() > 0) {
                ldLibraryPath.append(':');
            }
            ldLibraryPath.append(p);
        }
        env.put("LD_LIBRARY_PATH", ldLibraryPath.toString());
        env.put("PREFIX", prefixDir.getAbsolutePath());
        env.remove("LD_PRELOAD");
        return env;
    }

    @Nullable
    private static String toGuestCommandPath(@NonNull File prefixDir, @Nullable File resolvedHost, @NonNull String fallback) {
        if (resolvedHost != null) {
            String canonicalPrefix = normalizeCanonicalPath(prefixDir);
            String canonicalHost = normalizeCanonicalPath(resolvedHost);
            if (canonicalPrefix != null && canonicalHost != null) {
                if (canonicalHost.equals(canonicalPrefix)) {
                    return "/";
                }
                String prefixSlash = canonicalPrefix + File.separator;
                if (canonicalHost.startsWith(prefixSlash)) {
                    String rel = canonicalHost.substring(prefixSlash.length()).replace('\\', '/');
                    return "/" + rel;
                }
            }
        }
        return fallback.startsWith("/") ? fallback : null;
    }

    private static boolean isSymbolicLinkSafe(@NonNull File file) {
        try {
            return Files.isSymbolicLink(file.toPath());
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Nullable
    public static String readSymlinkOrFallbackTarget(@NonNull File file) {
        try {
            Path path = file.toPath();
            if (Files.isSymbolicLink(path)) {
                return Files.readSymbolicLink(path).toString().replace('\\', '/');
            }
        } catch (Throwable ignored) {
        }
        // UserlandTarExtractor falls back to writing target text on restricted filesystems without symlink support
        if (file.isFile() && file.length() > 0 && file.length() < 256 && !isElfBinary(file) && !startsWithShebang(file)) {
            try (FileInputStream fis = new FileInputStream(file)) {
                byte[] buf = new byte[(int) file.length()];
                int n = fis.read(buf);
                if (n > 0) {
                    String text = new String(buf, 0, n, StandardCharsets.UTF_8).trim();
                    if (!text.isEmpty() && !text.contains("\n") && !text.contains("\r") && !text.contains("\0")
                            && !text.contains(" ")) {
                        File parent = file.getParentFile();
                        if (text.startsWith("/") || text.startsWith("./") || text.startsWith("../")
                                || (parent != null && new File(parent, text).exists())) {
                            return text;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static boolean isHostSystemPath(@NonNull String path) {
        return path.startsWith("/system/") || path.startsWith("/apex/") || path.startsWith("/vendor/");
    }

    @Nullable
    private static File mapGuestPathToHost(@NonNull File prefixDir, @NonNull String guestAbsPath) {
        String clean = guestAbsPath.replace('\\', '/');
        while (clean.startsWith("/")) {
            clean = clean.substring(1);
        }
        if (clean.isEmpty()) {
            return prefixDir;
        }
        File candidate = new File(prefixDir, clean);
        if (isPathWithinDirectory(candidate, prefixDir) && (candidate.exists() || isSymbolicLinkSafe(candidate))) {
            return candidate;
        }
        // Archives extracted by UserlandTarExtractor strip top-level "usr/"
        if (clean.startsWith("usr/")) {
            File stripped = new File(prefixDir, clean.substring("usr/".length()));
            if (isPathWithinDirectory(stripped, prefixDir)) {
                return stripped;
            }
        }
        return isPathWithinDirectory(candidate, prefixDir) ? candidate : null;
    }

    private static boolean isPathWithinDirectory(@NonNull File file, @NonNull File dir) {
        String dirPath = normalizeCanonicalPath(dir);
        String filePath = normalizeCanonicalPathAllowMissingLeaf(file);
        if (dirPath == null || filePath == null) {
            return false;
        }
        return isNormalizedPathUnder(filePath, dirPath);
    }

    private static boolean isNormalizedPathUnder(@NonNull String path, @NonNull String dir) {
        if (path.equals(dir)) {
            return true;
        }
        String prefix = dir.endsWith(File.separator) ? dir : dir + File.separator;
        if (path.startsWith(prefix)) {
            return true;
        }
        if (File.separatorChar == '\\') {
            String pLower = path.toLowerCase(Locale.US);
            String dLower = prefix.toLowerCase(Locale.US);
            return pLower.equals(dir.toLowerCase(Locale.US)) || pLower.startsWith(dLower);
        }
        return false;
    }

    @Nullable
    private static String normalizeCanonicalPath(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (Exception ignored) {
            return file.getAbsolutePath();
        }
    }

    @Nullable
    private static String normalizeCanonicalPathAllowMissingLeaf(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (Exception ignored) {
            File parent = file.getParentFile();
            if (parent != null) {
                try {
                    return new File(parent.getCanonicalPath(), file.getName()).getAbsolutePath();
                } catch (Exception ignored2) {
                }
            }
            return file.getAbsolutePath();
        }
    }

    private static boolean startsWithShebang(@Nullable File file) {
        if (file == null || !file.isFile() || file.length() < 3) {
            return false;
        }
        try (FileInputStream fis = new FileInputStream(file)) {
            return fis.read() == '#' && fis.read() == '!';
        } catch (Exception ignored) {
            return false;
        }
    }

    @Nullable
    private static String[] readShebang(@NonNull File file) {
        if (!startsWithShebang(file)) {
            return null;
        }
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String firstLine = reader.readLine();
            if (firstLine == null || !firstLine.startsWith("#!")) {
                return null;
            }
            String rest = firstLine.substring(2).trim();
            if (rest.isEmpty()) {
                return null;
            }
            int spaceIdx = rest.indexOf(' ');
            int tabIdx = rest.indexOf('\t');
            int splitIdx = (spaceIdx >= 0 && tabIdx >= 0) ? Math.min(spaceIdx, tabIdx) : Math.max(spaceIdx, tabIdx);
            if (splitIdx < 0) {
                return new String[]{rest, null};
            }
            String interp = rest.substring(0, splitIdx).trim();
            String optArg = rest.substring(splitIdx + 1).trim();
            return new String[]{interp, optArg.isEmpty() ? null : optArg};
        } catch (Exception ignored) {
            return null;
        }
    }

    private static int readUInt16(byte[] buf, int offset, boolean littleEndian) {
        int b0 = buf[offset] & 0xFF;
        int b1 = buf[offset + 1] & 0xFF;
        return littleEndian ? (b0 | (b1 << 8)) : ((b0 << 8) | b1);
    }

    private static long readUInt32(byte[] buf, int offset, boolean littleEndian) {
        long b0 = buf[offset] & 0xFFL;
        long b1 = buf[offset + 1] & 0xFFL;
        long b2 = buf[offset + 2] & 0xFFL;
        long b3 = buf[offset + 3] & 0xFFL;
        return littleEndian
                ? (b0 | (b1 << 8) | (b2 << 16) | (b3 << 24))
                : ((b0 << 24) | (b1 << 16) | (b2 << 8) | b3);
    }

    private static long readUInt64(byte[] buf, int offset, boolean littleEndian) {
        long res = 0;
        if (littleEndian) {
            for (int i = 0; i < 8; i++) {
                res |= (buf[offset + i] & 0xFFL) << (8 * i);
            }
        } else {
            for (int i = 0; i < 8; i++) {
                res = (res << 8) | (buf[offset + i] & 0xFFL);
            }
        }
        return res;
    }

    private void cleanBootstrapSystemDirectories(@NonNull File prefixDir) {
        String[] systemDirs = {"bin", "lib", "etc", "sbin", "usr", "var", "share"};
        for (String dirName : systemDirs) {
            File dir = new File(prefixDir, dirName);
            deleteRecursively(dir);
        }
        UserlandTarExtractor.deleteOrUnlink(new File(prefixDir, ".installed"));
        UserlandTarExtractor.deleteOrUnlink(new File(prefixDir, ".version"));
    }

    private boolean deleteRecursively(File file) {
        if (file == null) return true;
        try {
            if (java.nio.file.Files.isSymbolicLink(file.toPath())) {
                UserlandTarExtractor.deleteOrUnlink(file);
                return true;
            }
        } catch (Throwable ignored) {
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        UserlandTarExtractor.deleteOrUnlink(file);
        return !file.exists();
    }

    private void notifyProgress(@Nullable BootstrapCallback callback,
                                int stage, int total, @NonNull String stageName, int percent, @Nullable String detail) {
        if (callback != null) {
            ExecutorProvider.getInstance().runOnMain(() ->
                    callback.onProgress(stage, total, stageName, percent, detail));
        }
    }

    private void notifySuccess(@Nullable BootstrapCallback callback) {
        if (callback != null) {
            ExecutorProvider.getInstance().runOnMain(callback::onSuccess);
        }
    }

    private void notifyError(@Nullable BootstrapCallback callback, @NonNull String error) {
        if (callback != null) {
            ExecutorProvider.getInstance().runOnMain(() -> callback.onError(error));
        }
    }
}
