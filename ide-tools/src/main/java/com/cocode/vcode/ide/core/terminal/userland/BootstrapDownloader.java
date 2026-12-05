package com.cocode.vcode.ide.core.terminal.userland;

import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/**
 * Downloads rootless Linux userland archives, verifies optional SHA-256 digests,
 * and coordinates cancellable background extraction.
 */
final class BootstrapDownloader {

    private volatile CancellationToken activeInstallToken = null;

    @NonNull
    String getNormalizedArch(@Nullable String[] supportedAbis) {
        if (supportedAbis != null && supportedAbis.length > 0) {
            String primary = supportedAbis[0].toLowerCase(Locale.ROOT);
            if (primary.contains("arm64") || primary.contains("aarch64")) return "aarch64";
            if (primary.contains("armeabi") || primary.contains("armv7")) return "arm";
            if (primary.contains("x86_64") || primary.contains("amd64")) return "x86_64";
            if (primary.contains("x86") || primary.contains("i686")) return "i686";
        }
        return "aarch64";
    }

    @NonNull
    String resolveDefaultDownloadUrl(@Nullable String[] supportedAbis) {
        return String.format(UserlandBootstrapManager.DEFAULT_BOOTSTRAP_URL_TEMPLATE,
                UserlandBootstrapManager.BOOTSTRAP_VERSION, getNormalizedArch(supportedAbis));
    }

    @NonNull
    String resolveDownloadUrl(@Nullable String customUrl, @Nullable String[] supportedAbis) {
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
                        return String.format(trimmed, getNormalizedArch(supportedAbis));
                    } else if (count >= 2) {
                        return String.format(trimmed,
                                UserlandBootstrapManager.BOOTSTRAP_VERSION, getNormalizedArch(supportedAbis));
                    }
                } catch (Exception ignored) {
                }
            }
            return trimmed;
        }
        return resolveDefaultDownloadUrl(supportedAbis);
    }

    @Nullable
    String fetchExpectedSha256(@NonNull String archiveUrl) {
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

    void cancelInstall() {
        CancellationToken token = activeInstallToken;
        if (token != null) {
            token.cancel();
        }
    }

    void installBootstrap(@NonNull UserlandEnvironment env,
                          @NonNull BootstrapInstaller installer,
                          @Nullable String customUrl,
                          @Nullable UserlandBootstrapManager.BootstrapCallback callback) {
        CancellationToken token = new CancellationToken();
        this.activeInstallToken = token;
        IdeScheduler.getInstance().runOnIo(() -> {
            File prefixDir = env.getPrefixDir();
            try {
                if (token.isCancelled()) {
                    installer.cleanBootstrapSystemDirectories(prefixDir);
                    notifyError(callback, "Installation cancelled.");
                    return;
                }
                notifyProgress(callback, 1, 4, "Preparing rootless directory structure", 10, null);

                installer.cleanBootstrapSystemDirectories(prefixDir);
                installer.createDirectories(env);

                if (token.isCancelled()) {
                    installer.cleanBootstrapSystemDirectories(prefixDir);
                    notifyError(callback, "Installation cancelled.");
                    return;
                }

                String downloadUrl = resolveDownloadUrl(customUrl, env.getSupportedAbis());
                boolean downloadSucceeded = false;
                String downloadErrorMsg = null;
                try {
                    notifyProgress(callback, 2, 4, "Downloading userland bootstrap archive", 25, downloadUrl);
                    String expectedSha256 = fetchExpectedSha256(downloadUrl);

                    if (token.isCancelled()) {
                        installer.cleanBootstrapSystemDirectories(prefixDir);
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
                    if (token.isCancelled() || e instanceof InterruptedIOException) {
                        errorMsg = "Installation cancelled.";
                    } else if (e instanceof FileNotFoundException || errorMsg.contains("404")) {
                        errorMsg = "Bootstrap archive not found (HTTP 404) at:\n" + downloadUrl
                                + "\nPlease check https://github.com/cocodestudio/vcode-userland-bootstrap/releases or configure a custom mirror.";
                    }
                    downloadErrorMsg = errorMsg;
                }

                if (token.isCancelled() || !downloadSucceeded) {
                    installer.cleanBootstrapSystemDirectories(prefixDir);
                    notifyError(callback, downloadErrorMsg != null ? downloadErrorMsg : "Installation cancelled.");
                    return;
                }

                notifyProgress(callback, 4, 4, "Configuring shell environment and permissions", 90, null);
                installer.ensureBaseEnvironment(env);

                try {
                    new File(prefixDir, ".installed").createNewFile();
                } catch (IOException ignored) {
                }
                try (FileWriter vw = new FileWriter(new File(prefixDir, ".version"))) {
                    vw.write(UserlandBootstrapManager.BOOTSTRAP_VERSION);
                }

                notifyProgress(callback, 4, 4, "Installation complete", 100, null);
                notifySuccess(callback);
            } catch (Exception e) {
                installer.cleanBootstrapSystemDirectories(prefixDir);
                notifyError(callback, "Bootstrap installation failed: " + e.getMessage());
            } finally {
                if (activeInstallToken == token) {
                    activeInstallToken = null;
                }
            }
        });
    }

    private void notifyProgress(@Nullable UserlandBootstrapManager.BootstrapCallback callback,
                                int stage, int total, @NonNull String stageName, int percent, @Nullable String detail) {
        if (callback != null) {
            IdeScheduler.getInstance().runOnUi(() ->
                    callback.onProgress(stage, total, stageName, percent, detail));
        }
    }

    private void notifySuccess(@Nullable UserlandBootstrapManager.BootstrapCallback callback) {
        if (callback != null) {
            IdeScheduler.getInstance().runOnUi(callback::onSuccess);
        }
    }

    private void notifyError(@Nullable UserlandBootstrapManager.BootstrapCallback callback, @NonNull String error) {
        if (callback != null) {
            IdeScheduler.getInstance().runOnUi(() -> callback.onError(error));
        }
    }
}
