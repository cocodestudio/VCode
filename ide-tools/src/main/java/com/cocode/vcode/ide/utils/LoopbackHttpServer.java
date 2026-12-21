package com.cocode.vcode.ide.utils;

import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.platform.SafContentPort;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Embedded HTTP/1.1 loopback server bound strictly to {@code 127.0.0.1:0}.
 * Serves live {@link DocumentStore} snapshots, {@link DefaultVirtualFileSystem} resources,
 * and SAF {@code content://} documents on {@link IdeScheduler.Lane#NETWORK} with
 * cache-busting headers, traversal confinement, 8 KB streaming, and HTTP {@code 206}/{@code 416} ranges.
 */
final class LoopbackHttpServer {

    private static final int SOCKET_TIMEOUT_MS = 5000;
    private static final int STREAM_BUFFER_BYTES = 8192;

    private final File documentRoot;
    private volatile File restrictedSingleFile;
    private ServerSocket serverSocket;
    private volatile boolean running = false;
    private int port = 8080;
    private Thread acceptThread;

    LoopbackHttpServer(@Nullable File documentRoot) {
        this.documentRoot = documentRoot;
    }

    void setRestrictedSingleFile(@Nullable File file) {
        this.restrictedSingleFile = file;
    }

    boolean isRunning() {
        return running;
    }

    int getPort() {
        return port;
    }

    void start() {
        if (running) return;
        try {
            serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            port = serverSocket.getLocalPort();
            running = true;

            acceptThread = IdeScheduler.newDaemonThread("vcode-local-webserver", () -> {
                try {
                    while (running) {
                        Socket socket = serverSocket.accept();
                        IdeScheduler.getInstance().execute(IdeScheduler.Lane.NETWORK, () -> handleRequest(socket));
                    }
                } catch (Exception ignored) {
                    if (running) {
                        running = false;
                    }
                }
            });
            acceptThread.start();
        } catch (Exception e) {
            running = false;
        }
    }

    void stop() {
        running = false;
        try {
            if (serverSocket != null) {
                serverSocket.close();
            }
        } catch (Exception ignored) {
        }
        try {
            if (acceptThread != null) {
                acceptThread.interrupt();
                acceptThread = null;
            }
        } catch (Exception ignored) {
        }
    }

    String getUrl(@Nullable String fileName) {
        if (fileName == null || fileName.isEmpty()) {
            return "http://localhost:" + port + "/";
        }
        String normalized = fileName.startsWith("/") ? fileName.substring(1) : fileName;
        return "http://localhost:" + port + "/" + normalized;
    }

    private void handleRequest(Socket socket) {
        try (Socket client = socket) {
            try {
                client.setSoTimeout(SOCKET_TIMEOUT_MS);
            } catch (Exception ignored) {
            }

            try (BufferedReader in = new BufferedReader(
                    new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                 OutputStream out = client.getOutputStream()) {

                String request = in.readLine();
                if (request == null || request.trim().isEmpty()) {
                    return;
                }

                String[] parts = request.trim().split("\\s+");
                if (parts.length < 2) {
                    writeResponse(out, "400 Bad Request", "text/plain", new byte[0], true);
                    return;
                }

                Map<String, String> requestHeaders = new HashMap<>();
                if (parts.length >= 3) {
                    String headerLine;
                    while ((headerLine = in.readLine()) != null) {
                        if (headerLine.isEmpty()) break;
                        int colon = headerLine.indexOf(':');
                        if (colon > 0) {
                            requestHeaders.put(
                                    headerLine.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                                    headerLine.substring(colon + 1).trim());
                        }
                    }
                }

                String method = parts[0].toUpperCase(Locale.ROOT);
                boolean sendBody = !"HEAD".equals(method);
                if (!"GET".equals(method) && !"HEAD".equals(method)) {
                    writeResponse(out, "405 Method Not Allowed", "text/plain", new byte[0], true);
                    return;
                }

                String rangeHeader = requestHeaders.get("range");
                ParsedTarget target = parseRequestTarget(parts[1]);
                if (target.contentUri != null) {
                    serveContentUri(out, target.contentUri, rangeHeader, sendBody);
                    return;
                }
                servePathTarget(out, target.path, rangeHeader, sendBody);
            }
        } catch (Exception ignored) {
        }
    }

    private void servePathTarget(@NonNull OutputStream out,
                                 @NonNull String rawRelativePath,
                                 @Nullable String rangeHeader,
                                 boolean sendBody) throws IOException {
        String relPath = normalizeRelativePath(rawRelativePath);
        if (relPath == null) {
            writeResponse(out, "403 Forbidden", "text/plain", new byte[0], sendBody);
            return;
        }
        if (relPath.isEmpty() || relPath.endsWith("/")) {
            File singleFile = restrictedSingleFile;
            relPath = relPath + (singleFile != null ? singleFile.getName() : "index.html");
        }

        DocumentStore docStore = DocumentStore.getInstance();
        DefaultVirtualFileSystem vfs = DefaultVirtualFileSystem.getInstance();

        if (documentRoot != null) {
            File candidate = new File(documentRoot, relPath);
            String rootCanonical = documentRoot.getCanonicalPath();
            String targetCanonical = candidate.getCanonicalPath();
            String rootPrefix = rootCanonical.endsWith(File.separator)
                    ? rootCanonical : (rootCanonical + File.separator);

            if (!targetCanonical.equals(rootCanonical) && !targetCanonical.startsWith(rootPrefix)) {
                writeResponse(out, "403 Forbidden", "text/plain", new byte[0], sendBody);
                return;
            }

            File singleFile = restrictedSingleFile;
            if (singleFile != null && !targetCanonical.equals(singleFile.getCanonicalPath())) {
                writeResponse(out, "403 Forbidden", "text/plain", new byte[0], sendBody);
                return;
            }

            String canonicalKey = UriNormalizer.normalize(targetCanonical);
            TextSnapshot snapshot = canonicalKey != null ? docStore.getSnapshot(canonicalKey) : null;
            if (snapshot != null) {
                serveSnapshot(out, snapshot, candidate.getName(), relPath, sendBody);
                return;
            }

            VirtualFile vf = canonicalKey != null ? vfs.findFile(canonicalKey) : null;
            if (vf != null && !vf.isDirectory() && vfs.exists(vf)) {
                String mimeType = getMimeType(vf.getName());
                long fileLength = candidate.isFile() ? candidate.length() : vf.length();
                boolean isBinary = !isHtmlDocument(vf.getName(), relPath, null) && isBinaryAsset(mimeType, vf.getName());

                if (isBinary && (rangeHeader != null || fileLength > LocalWebServer.LARGE_FILE_STREAM_THRESHOLD)) {
                    if (candidate.isFile()) {
                        streamLocalFile(out, candidate, mimeType, fileLength, rangeHeader, sendBody);
                        return;
                    }
                }
                serveBytes(out, vfs.readBytes(vf), vf.getName(), relPath, null, rangeHeader, sendBody);
                return;
            }
        }

        for (String openUri : docStore.getOpenUris()) {
            if (!UriNormalizer.isContentUri(openUri) && !openUri.startsWith("virtual://")) {
                continue;
            }
            TextSnapshot snapshot = docStore.getSnapshot(openUri);
            if (snapshot == null) continue;
            VirtualFile uriVf = UriNormalizer.isContentUri(openUri) ? vfs.findFileByUri(openUri) : null;
            String candidateName = uriVf != null ? uriVf.getName() : extractLastPathSegment(openUri);
            if (relPath.equals(candidateName) || openUri.equals(relPath)) {
                serveSnapshot(out, snapshot, candidateName, relPath, sendBody);
                return;
            }
        }

        writeResponse(out, "404 Not Found", "text/plain", new byte[0], sendBody);
    }

    private void serveContentUri(@NonNull OutputStream out,
                                 @NonNull String contentUri,
                                 @Nullable String rangeHeader,
                                 boolean sendBody) throws IOException {
        DocumentStore docStore = DocumentStore.getInstance();
        DefaultVirtualFileSystem vfs = DefaultVirtualFileSystem.getInstance();

        TextSnapshot snapshot = docStore.getSnapshot(contentUri);
        VirtualFile vf = vfs.findFileByUri(contentUri);
        String nameHint = vf != null ? vf.getName() : extractLastPathSegment(contentUri);

        if (snapshot != null) {
            serveSnapshot(out, snapshot, nameHint, contentUri, sendBody);
            return;
        }

        if (vf != null && !vf.isDirectory() && vfs.exists(vf)) {
            String resolvedMime = resolveContentMimeType(nameHint, contentUri, null);
            long fileLength = vf.length();
            boolean isBinary = !isHtmlDocument(nameHint, contentUri, null) && isBinaryAsset(resolvedMime, nameHint);

            if (isBinary && (rangeHeader != null || fileLength > LocalWebServer.LARGE_FILE_STREAM_THRESHOLD)) {
                SafContentPort safPort = SafContentPort.Global.get();
                if (safPort != null && vf.getUri() != null) {
                    try (InputStream in = safPort.openInputStream(vf.getUri())) {
                        if (in != null) {
                            streamInputStream(out, in, resolvedMime, fileLength, rangeHeader, sendBody);
                            return;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (vf.toJavaFile() != null && vf.toJavaFile().isFile()) {
                    streamLocalFile(out, vf.toJavaFile(), resolvedMime, fileLength, rangeHeader, sendBody);
                    return;
                }
            }
            serveBytes(out, vfs.readBytes(vf), nameHint, contentUri, resolvedMime, rangeHeader, sendBody);
            return;
        }

        writeResponse(out, "404 Not Found", "text/plain", new byte[0], sendBody);
    }

    private void serveSnapshot(@NonNull OutputStream out,
                               @NonNull TextSnapshot snapshot,
                               @Nullable String fileName,
                               @NonNull String pathHint,
                               boolean sendBody) throws IOException {
        String text = snapshot.getText();
        String lang = snapshot.getLanguageId();
        if (isHtmlDocument(fileName, pathHint, lang)) {
            String injected = PreviewHtmlInjector.injectPreviewScripts(text, documentRoot);
            writeResponse(out, "200 OK", "text/html", injected.getBytes(StandardCharsets.UTF_8), sendBody);
            return;
        }

        String mimeType = resolveSnapshotMimeType(fileName, pathHint, lang);
        if ("application/javascript".equals(mimeType) || (fileName != null && fileName.endsWith(".js"))) {
            if (CjsToEsmTransformer.isNodeModulesJsPath(pathHint)
                    || (documentRoot != null && pathHint.contains("node_modules"))) {
                File targetFile = documentRoot != null ? resolveFileWithinRoot(documentRoot, pathHint) : null;
                if (CjsToEsmTransformer.isCommonJsModule(text, targetFile, documentRoot)) {
                    String wrapped = CjsToEsmTransformer.wrapCommonJsToEsm(text);
                    writeResponse(out, "200 OK", "application/javascript",
                            wrapped.getBytes(StandardCharsets.UTF_8), sendBody);
                    return;
                }
            }
        }
        writeResponse(out, "200 OK", mimeType, text.getBytes(StandardCharsets.UTF_8), sendBody);
    }

    private void serveBytes(@NonNull OutputStream out,
                            @NonNull byte[] rawBytes,
                            @Nullable String fileName,
                            @NonNull String pathHint,
                            @Nullable String explicitMimeType,
                            @Nullable String rangeHeader,
                            boolean sendBody) throws IOException {
        String mimeType = explicitMimeType != null && !explicitMimeType.isEmpty()
                ? explicitMimeType
                : getMimeType(fileName != null ? fileName : pathHint);

        if ("text/html".equalsIgnoreCase(mimeType) || isHtmlDocument(fileName, pathHint, null)) {
            String injected = PreviewHtmlInjector.injectPreviewScripts(
                    new String(rawBytes, StandardCharsets.UTF_8), documentRoot);
            writeResponse(out, "200 OK", "text/html", injected.getBytes(StandardCharsets.UTF_8), null, sendBody);
            return;
        }

        if ("application/javascript".equals(mimeType) || (fileName != null && fileName.endsWith(".js"))) {
            if (CjsToEsmTransformer.isNodeModulesJsPath(pathHint)
                    || (documentRoot != null && pathHint.contains("node_modules"))) {
                String code = new String(rawBytes, StandardCharsets.UTF_8);
                File targetFile = documentRoot != null ? resolveFileWithinRoot(documentRoot, pathHint) : null;
                if (CjsToEsmTransformer.isCommonJsModule(code, targetFile, documentRoot)) {
                    String wrapped = CjsToEsmTransformer.wrapCommonJsToEsm(code);
                    writeResponse(out, "200 OK", "application/javascript",
                            wrapped.getBytes(StandardCharsets.UTF_8), null, sendBody);
                    return;
                }
            }
        }

        boolean isBinary = isBinaryAsset(mimeType, fileName != null ? fileName : pathHint);
        if (isBinary && rangeHeader != null) {
            LocalWebServer.ByteRange range = parseByteRange(rangeHeader, rawBytes.length);
            if (range == LocalWebServer.INVALID_RANGE) {
                writeRangeNotSatisfiable(out, rawBytes.length);
                return;
            }
            writeRangeByteResponse(out, "206 Partial Content", mimeType, rawBytes, range, sendBody);
            return;
        }
        writeResponse(out, "200 OK", mimeType, rawBytes, isBinary ? "bytes" : null, sendBody);
    }

    private void streamLocalFile(@NonNull OutputStream out,
                                 @NonNull File file,
                                 @NonNull String mimeType,
                                 long fileLength,
                                 @Nullable String rangeHeader,
                                 boolean sendBody) throws IOException {
        LocalWebServer.ByteRange range = null;
        if (rangeHeader != null) {
            range = parseByteRange(rangeHeader, fileLength);
            if (range == LocalWebServer.INVALID_RANGE) {
                writeRangeNotSatisfiable(out, fileLength);
                return;
            }
        }
        try (FileInputStream in = new FileInputStream(file)) {
            if (range != null) {
                if (range.start > 0) {
                    in.getChannel().position(range.start);
                }
                writeStreamingRangeResponse(out, in, mimeType, range, sendBody);
            } else {
                writeStreamingFullResponse(out, in, mimeType, fileLength, sendBody);
            }
        }
    }

    private static void streamInputStream(@NonNull OutputStream out,
                                          @NonNull InputStream in,
                                          @NonNull String mimeType,
                                          long fileLength,
                                          @Nullable String rangeHeader,
                                          boolean sendBody) throws IOException {
        LocalWebServer.ByteRange range = null;
        if (rangeHeader != null) {
            range = parseByteRange(rangeHeader, fileLength);
            if (range == LocalWebServer.INVALID_RANGE) {
                writeRangeNotSatisfiable(out, fileLength);
                return;
            }
        }
        if (range != null) {
            long toSkip = range.start;
            while (toSkip > 0) {
                long skipped = in.skip(toSkip);
                if (skipped <= 0) {
                    if (in.read() == -1) break;
                    toSkip--;
                } else {
                    toSkip -= skipped;
                }
            }
            writeStreamingRangeResponse(out, in, mimeType, range, sendBody);
        } else {
            writeStreamingFullResponse(out, in, mimeType, fileLength, sendBody);
        }
    }

    @Nullable
    static LocalWebServer.ByteRange parseByteRange(@Nullable String rangeHeader, long totalLength) {
        if (rangeHeader == null || !rangeHeader.startsWith("bytes=")) return null;
        if (totalLength <= 0) return LocalWebServer.INVALID_RANGE;
        String spec = rangeHeader.substring(6).trim();
        int comma = spec.indexOf(',');
        if (comma >= 0) spec = spec.substring(0, comma).trim();
        int dash = spec.indexOf('-');
        if (dash < 0) return null;
        try {
            long start;
            long end;
            if (dash == 0) {
                long suffix = Long.parseLong(spec.substring(1).trim());
                if (suffix <= 0) return LocalWebServer.INVALID_RANGE;
                start = suffix >= totalLength ? 0 : (totalLength - suffix);
                end = totalLength - 1;
            } else if (dash == spec.length() - 1) {
                start = Long.parseLong(spec.substring(0, dash).trim());
                end = totalLength - 1;
            } else {
                start = Long.parseLong(spec.substring(0, dash).trim());
                end = Long.parseLong(spec.substring(dash + 1).trim());
            }
            if (start < 0 || start > end || start >= totalLength) return LocalWebServer.INVALID_RANGE;
            if (end >= totalLength) end = totalLength - 1;
            return new LocalWebServer.ByteRange(start, end, totalLength);
        } catch (NumberFormatException e) {
            return LocalWebServer.INVALID_RANGE;
        }
    }

    private static void writeRangeNotSatisfiable(@NonNull OutputStream out, long totalLength) throws IOException {
        String headers = "HTTP/1.1 416 Range Not Satisfiable\r\n"
                + "Content-Type: text/plain\r\n"
                + "Content-Range: bytes */" + totalLength + "\r\n"
                + "Content-Length: 0\r\n"
                + "Accept-Ranges: bytes\r\n"
                + LocalWebServer.HEADER_CACHE_CONTROL + ": " + LocalWebServer.CACHE_CONTROL_NO_CACHE + "\r\n"
                + LocalWebServer.HEADER_PRAGMA + ": " + LocalWebServer.PRAGMA_NO_CACHE + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static void writeStreamingFullResponse(@NonNull OutputStream out,
                                                   @NonNull InputStream in,
                                                   @NonNull String mimeType,
                                                   long contentLength,
                                                   boolean sendBody) throws IOException {
        String contentTypeHeader = isUtf8TextMime(mimeType) ? (mimeType + "; charset=utf-8") : mimeType;
        String headers = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: " + contentTypeHeader + "\r\n"
                + "Content-Length: " + contentLength + "\r\n"
                + "Accept-Ranges: bytes\r\n"
                + LocalWebServer.HEADER_CACHE_CONTROL + ": " + LocalWebServer.CACHE_CONTROL_NO_CACHE + "\r\n"
                + LocalWebServer.HEADER_PRAGMA + ": " + LocalWebServer.PRAGMA_NO_CACHE + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.UTF_8));
        if (sendBody) {
            byte[] buf = new byte[STREAM_BUFFER_BYTES];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
        }
        out.flush();
    }

    private static void writeStreamingRangeResponse(@NonNull OutputStream out,
                                                    @NonNull InputStream in,
                                                    @NonNull String mimeType,
                                                    @NonNull LocalWebServer.ByteRange range,
                                                    boolean sendBody) throws IOException {
        String contentTypeHeader = isUtf8TextMime(mimeType) ? (mimeType + "; charset=utf-8") : mimeType;
        long contentLength = range.getLength();
        String headers = "HTTP/1.1 206 Partial Content\r\n"
                + "Content-Type: " + contentTypeHeader + "\r\n"
                + "Content-Length: " + contentLength + "\r\n"
                + "Content-Range: " + range.toContentRangeHeader() + "\r\n"
                + "Accept-Ranges: bytes\r\n"
                + LocalWebServer.HEADER_CACHE_CONTROL + ": " + LocalWebServer.CACHE_CONTROL_NO_CACHE + "\r\n"
                + LocalWebServer.HEADER_PRAGMA + ": " + LocalWebServer.PRAGMA_NO_CACHE + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.UTF_8));
        if (sendBody && contentLength > 0) {
            byte[] buf = new byte[STREAM_BUFFER_BYTES];
            long remaining = contentLength;
            while (remaining > 0) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, remaining));
                if (n == -1) break;
                out.write(buf, 0, n);
                remaining -= n;
            }
        }
        out.flush();
    }

    private static void writeRangeByteResponse(@NonNull OutputStream out,
                                               @NonNull String statusLine,
                                               @NonNull String mimeType,
                                               @NonNull byte[] fullBody,
                                               @NonNull LocalWebServer.ByteRange range,
                                               boolean sendBody) throws IOException {
        String contentTypeHeader = isUtf8TextMime(mimeType) ? (mimeType + "; charset=utf-8") : mimeType;
        long contentLength = range.getLength();
        String headers = "HTTP/1.1 " + statusLine + "\r\n"
                + "Content-Type: " + contentTypeHeader + "\r\n"
                + "Content-Length: " + contentLength + "\r\n"
                + "Content-Range: " + range.toContentRangeHeader() + "\r\n"
                + "Accept-Ranges: bytes\r\n"
                + LocalWebServer.HEADER_CACHE_CONTROL + ": " + LocalWebServer.CACHE_CONTROL_NO_CACHE + "\r\n"
                + LocalWebServer.HEADER_PRAGMA + ": " + LocalWebServer.PRAGMA_NO_CACHE + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.UTF_8));
        if (sendBody && contentLength > 0) {
            out.write(fullBody, (int) range.start, (int) contentLength);
        }
        out.flush();
    }

    private static void writeResponse(@NonNull OutputStream out,
                                      @NonNull String statusLine,
                                      @NonNull String mimeType,
                                      @NonNull byte[] body,
                                      boolean sendBody) throws IOException {
        writeResponse(out, statusLine, mimeType, body, null, sendBody);
    }

    private static void writeResponse(@NonNull OutputStream out,
                                      @NonNull String statusLine,
                                      @NonNull String mimeType,
                                      @NonNull byte[] body,
                                      @Nullable String acceptRanges,
                                      boolean sendBody) throws IOException {
        String contentTypeHeader = isUtf8TextMime(mimeType) ? (mimeType + "; charset=utf-8") : mimeType;
        StringBuilder headers = new StringBuilder();
        headers.append("HTTP/1.1 ").append(statusLine).append("\r\n")
                .append("Content-Type: ").append(contentTypeHeader).append("\r\n")
                .append("Content-Length: ").append(body.length).append("\r\n");
        if (acceptRanges != null) {
            headers.append("Accept-Ranges: ").append(acceptRanges).append("\r\n");
        }
        headers.append(LocalWebServer.HEADER_CACHE_CONTROL).append(": ").append(LocalWebServer.CACHE_CONTROL_NO_CACHE).append("\r\n")
                .append(LocalWebServer.HEADER_PRAGMA).append(": ").append(LocalWebServer.PRAGMA_NO_CACHE).append("\r\n")
                .append("Access-Control-Allow-Origin: *\r\n")
                .append("Connection: close\r\n\r\n");
        out.write(headers.toString().getBytes(StandardCharsets.UTF_8));
        if (sendBody && body.length > 0) {
            out.write(body);
        }
        out.flush();
    }

    @NonNull
    static String getMimeType(@Nullable String path) {
        if (path == null) return "text/plain";
        String lower = path.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        if (q >= 0) lower = lower.substring(0, q);
        int h = lower.indexOf('#');
        if (h >= 0) lower = lower.substring(0, h);

        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html";
        if (lower.endsWith(".css")) return "text/css";
        if (lower.endsWith(".js") || lower.endsWith(".mjs") || lower.endsWith(".cjs")) return "application/javascript";
        if (lower.endsWith(".json") || lower.endsWith(".map")) return "application/json";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".ico")) return "image/x-icon";
        if (lower.endsWith(".wasm")) return "application/wasm";
        if (lower.endsWith(".woff")) return "font/woff";
        if (lower.endsWith(".woff2")) return "font/woff2";
        if (lower.endsWith(".ttf")) return "font/ttf";
        if (lower.endsWith(".otf")) return "font/otf";
        if (lower.endsWith(".mp4")) return "video/mp4";
        if (lower.endsWith(".webm")) return "video/webm";
        if (lower.endsWith(".ogg")) return "audio/ogg";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".wav")) return "audio/wav";
        if (lower.endsWith(".flac")) return "audio/flac";
        return "text/plain";
    }

    static boolean isUtf8TextMime(@Nullable String mimeType) {
        if (mimeType == null) return false;
        String lower = mimeType.toLowerCase(Locale.ROOT);
        return lower.startsWith("text/")
                || "application/javascript".equals(lower)
                || "application/json".equals(lower)
                || "image/svg+xml".equals(lower);
    }

    static boolean isHtmlDocument(@Nullable String fileName,
                                  @Nullable String pathOrUri,
                                  @Nullable String languageId) {
        if ("html".equalsIgnoreCase(languageId)) return true;
        return hasHtmlExtension(fileName) || hasHtmlExtension(pathOrUri);
    }

    private static boolean hasHtmlExtension(@Nullable String nameOrPath) {
        if (nameOrPath == null) return false;
        String lower = nameOrPath.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        if (q >= 0) lower = lower.substring(0, q);
        int h = lower.indexOf('#');
        if (h >= 0) lower = lower.substring(0, h);
        return lower.endsWith(".html") || lower.endsWith(".htm");
    }

    @NonNull
    static String resolveSnapshotMimeType(@Nullable String fileName,
                                          @NonNull String pathHint,
                                          @Nullable String languageId) {
        if ("html".equalsIgnoreCase(languageId)) return "text/html";
        if ("javascript".equalsIgnoreCase(languageId) || "typescript".equalsIgnoreCase(languageId)) {
            String byExt = getMimeType(fileName != null ? fileName : pathHint);
            return "text/plain".equals(byExt) ? "application/javascript" : byExt;
        }
        if ("css".equalsIgnoreCase(languageId)) return "text/css";
        if ("json".equalsIgnoreCase(languageId)) return "application/json";
        if ("svg".equalsIgnoreCase(languageId) || "xml".equalsIgnoreCase(languageId)) {
            String byExt = getMimeType(fileName != null ? fileName : pathHint);
            if (!"text/plain".equals(byExt)) return byExt;
        }
        return getMimeType(fileName != null ? fileName : pathHint);
    }

    @NonNull
    static String resolveContentMimeType(@Nullable String fileName,
                                         @NonNull String contentUri,
                                         @Nullable String languageId) {
        if (languageId != null && !"plaintext".equalsIgnoreCase(languageId)) {
            String fromLang = resolveSnapshotMimeType(fileName, contentUri, languageId);
            if (!"text/plain".equals(fromLang)) return fromLang;
        }
        if (fileName != null && fileName.contains(".")) return getMimeType(fileName);
        try {
            SafContentPort safPort = SafContentPort.Global.get();
            String resolverType = safPort != null ? safPort.getMimeType(VfsUri.parse(contentUri)) : null;
            if (resolverType != null && !resolverType.isEmpty()) return resolverType;
        } catch (Throwable ignored) {
        }
        return getMimeType(fileName != null ? fileName : contentUri);
    }

    static boolean isBinaryAsset(@Nullable String mimeType, @Nullable String fileName) {
        if (mimeType != null) {
            String lower = mimeType.toLowerCase(Locale.ROOT);
            if (lower.startsWith("video/")
                    || lower.startsWith("audio/")
                    || lower.startsWith("font/")
                    || "application/wasm".equals(lower)
                    || "application/octet-stream".equals(lower)) {
                return true;
            }
            if (lower.startsWith("image/") && !"image/svg+xml".equals(lower)) return true;
        }
        if (fileName != null) {
            String lower = fileName.toLowerCase(Locale.ROOT);
            return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                    || lower.endsWith(".gif") || lower.endsWith(".webp") || lower.endsWith(".ico")
                    || lower.endsWith(".mp4") || lower.endsWith(".webm") || lower.endsWith(".ogg")
                    || lower.endsWith(".mp3") || lower.endsWith(".wav") || lower.endsWith(".flac")
                    || lower.endsWith(".wasm")
                    || lower.endsWith(".woff") || lower.endsWith(".woff2")
                    || lower.endsWith(".ttf") || lower.endsWith(".otf");
        }
        return false;
    }

    @NonNull
    private static ParsedTarget parseRequestTarget(@NonNull String rawTarget) {
        int hashIdx = rawTarget.indexOf('#');
        String withoutFragment = hashIdx >= 0 ? rawTarget.substring(0, hashIdx) : rawTarget;
        int qIdx = withoutFragment.indexOf('?');
        String rawPath = qIdx >= 0 ? withoutFragment.substring(0, qIdx) : withoutFragment;
        String rawQuery = qIdx >= 0 ? withoutFragment.substring(qIdx + 1) : null;

        if (rawQuery != null && !rawQuery.isEmpty()) {
            String uriParam = extractQueryParam(rawQuery, "uri");
            if (uriParam != null && UriNormalizer.isContentUri(uriParam)) {
                return new ParsedTarget("", uriParam);
            }
        }
        if (UriNormalizer.isContentUri(rawPath)) return new ParsedTarget("", rawPath);
        if (rawPath.startsWith("/") && UriNormalizer.isContentUri(rawPath.substring(1))) {
            return new ParsedTarget("", rawPath.substring(1));
        }
        return new ParsedTarget(decodePathComponent(rawPath), null);
    }

    @Nullable
    private static String extractQueryParam(@NonNull String rawQuery, @NonNull String targetKey) {
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String key = decodePathComponent(pair.substring(0, eq));
            if (targetKey.equals(key)) {
                String rawValue = pair.substring(eq + 1);
                return UriNormalizer.isContentUri(rawValue) ? rawValue : decodePathComponent(rawValue);
            }
        }
        return null;
    }

    @NonNull
    private static String decodePathComponent(@NonNull String raw) {
        if (raw.indexOf('%') < 0) return raw;
        try {
            return URLDecoder.decode(raw.replace("+", "%2B"), StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return raw;
        }
    }

    @Nullable
    private static String normalizeRelativePath(@NonNull String rawPath) {
        String cleaned = rawPath.replace('\\', '/');
        while (cleaned.startsWith("/")) cleaned = cleaned.substring(1);
        if (cleaned.isEmpty()) return "";
        boolean trailingSlash = cleaned.endsWith("/");
        String[] parts = cleaned.split("/");
        List<String> segments = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part)) continue;
            if ("..".equals(part)) {
                if (segments.isEmpty()) return null;
                segments.remove(segments.size() - 1);
            } else {
                segments.add(part);
            }
        }
        if (segments.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segments.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(segments.get(i));
        }
        if (trailingSlash) sb.append('/');
        return sb.toString();
    }

    @Nullable
    private static String extractLastPathSegment(@NonNull String uriString) {
        try {
            String decoded = VfsUri.parse(uriString).getLastPathSegment();
            if (decoded != null && !decoded.isEmpty()) {
                int slash = decoded.lastIndexOf('/');
                if (slash >= 0 && slash < decoded.length() - 1) return decoded.substring(slash + 1);
                int colon = decoded.lastIndexOf(':');
                if (colon >= 0 && colon < decoded.length() - 1) return decoded.substring(colon + 1);
                return decoded;
            }
        } catch (Throwable ignored) {
        }
        int slash = uriString.lastIndexOf('/');
        return (slash >= 0 && slash < uriString.length() - 1) ? uriString.substring(slash + 1) : uriString;
    }

    @Nullable
    private static File resolveFileWithinRoot(@NonNull File root, @NonNull String pathHint) {
        String rel = normalizeRelativePath(pathHint);
        return rel != null ? new File(root, rel) : null;
    }

    private static final class ParsedTarget {
        final String path;
        final String contentUri;

        ParsedTarget(@NonNull String path, @Nullable String contentUri) {
            this.path = path;
            this.contentUri = contentUri;
        }
    }
}
