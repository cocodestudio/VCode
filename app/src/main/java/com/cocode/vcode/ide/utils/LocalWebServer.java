package com.cocode.vcode.ide.utils;

import com.cocode.vcode.ide.core.console.VCodeConsoleBridge;
import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.lsp.resolution.PackageManifestCache;
import com.cocode.vcode.ide.core.platform.SafContentPort;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import org.json.JSONArray;
import org.json.JSONObject;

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
import java.net.SocketException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight embedded HTTP server running on the device loopback interface.
 * Serves workspace project files, live {@link DocumentStore} editor buffers,
 * and SAF {@code content://} documents through {@link DefaultVirtualFileSystem},
 * while injecting browser import maps and console interception into HTML pages.
 */
public class LocalWebServer {

    public static final String HEADER_CACHE_CONTROL = "Cache-Control";
    public static final String CACHE_CONTROL_NO_CACHE = "no-store, no-cache, must-revalidate, max-age=0";
    public static final String HEADER_PRAGMA = "Pragma";
    public static final String PRAGMA_NO_CACHE = "no-cache";

    public static final long LARGE_FILE_STREAM_THRESHOLD = 1024 * 1024; // 1 MB streaming threshold

    public static final ByteRange INVALID_RANGE = new ByteRange(-1, -1, -1);

    public static final class ByteRange {
        public final long start;
        public final long end;
        public final long totalLength;

        public ByteRange(long start, long end, long totalLength) {
            this.start = start;
            this.end = end;
            this.totalLength = totalLength;
        }

        public long getLength() {
            return (start >= 0 && end >= start) ? (end - start + 1) : 0;
        }

        @NonNull
        public String toContentRangeHeader() {
            return "bytes " + start + "-" + end + "/" + totalLength;
        }
    }

    private static final int SOCKET_TIMEOUT_MS = 5000;

    private final File documentRoot;
    private ServerSocket serverSocket;
    private volatile boolean isRunning = false;
    private int port = 8080;
    private Thread serverThread;

    public LocalWebServer(File documentRoot) {
        this.documentRoot = documentRoot;
    }

    public boolean isRunning() {
        return isRunning;
    }

    public int getPort() {
        return port;
    }

    /**
     * Starts the embedded server on an auto-allocated local port.
     */
    public void start() {
        if (isRunning) return;

        try {
            // Port 0 asks the OS for an ephemeral free port strictly on the loopback interface (127.0.0.1)
            serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            port = serverSocket.getLocalPort();
            isRunning = true;

            serverThread = com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler.newDaemonThread(
                    "vcode-local-webserver",
                    () -> {
                        try {
                            while (isRunning) {
                                Socket socket = serverSocket.accept();
                                com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler.getInstance()
                                        .runOnNetwork(() -> handleRequest(socket));
                            }
                        } catch (Exception e) {
                            if (isRunning) {
                                isRunning = false;
                            }
                        }
                    });
            serverThread.start();
        } catch (Exception e) {
            isRunning = false;
        }
    }

    /**
     * Stops the embedded server and releases the server socket.
     */
    public void stop() {
        isRunning = false;
        try {
            if (serverSocket != null) {
                serverSocket.close();
            }
        } catch (Exception ignored) {
        }
        try {
            if (serverThread != null) {
                serverThread.interrupt();
                serverThread = null;
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Returns the HTTP localhost URL for the specified file in the document root.
     */
    public String getUrl(String fileName) {
        if (fileName == null || fileName.isEmpty()) {
            return "http://localhost:" + port + "/";
        }
        String normalized = fileName.startsWith("/") ? fileName.substring(1) : fileName;
        return "http://localhost:" + port + "/" + normalized;
    }

    /**
     * Handles incoming HTTP requests, resolving against open editor snapshots,
     * SAF content URIs, and VFS/disk project files with cache-busting headers.
     */
    private void handleRequest(Socket socket) {
        try (Socket client = socket) {
            try {
                client.setSoTimeout(SOCKET_TIMEOUT_MS);
            } catch (Exception ignored) {
            }

            try (BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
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
                        if (headerLine.isEmpty()) {
                            break;
                        }
                        int colon = headerLine.indexOf(':');
                        if (colon > 0) {
                            String name = headerLine.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                            String value = headerLine.substring(colon + 1).trim();
                            requestHeaders.put(name, value);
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
            relPath = relPath + "index.html";
        }

        DocumentStore docStore = DocumentStore.getInstance();
        DefaultVirtualFileSystem vfs = DefaultVirtualFileSystem.getInstance();

        if (documentRoot != null) {
            File candidate = new File(documentRoot, relPath);
            String rootCanonical = documentRoot.getCanonicalPath();
            String targetCanonical = candidate.getCanonicalPath();
            String rootPrefix = rootCanonical.endsWith(File.separator)
                    ? rootCanonical
                    : (rootCanonical + File.separator);

            if (!targetCanonical.equals(rootCanonical) && !targetCanonical.startsWith(rootPrefix)) {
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

                if (isBinary && (rangeHeader != null || fileLength > LARGE_FILE_STREAM_THRESHOLD)) {
                    if (candidate.isFile()) {
                        streamLocalFile(out, candidate, mimeType, fileLength, rangeHeader, sendBody);
                        return;
                    }
                }
                byte[] bytes = vfs.readBytes(vf);
                serveBytes(out, bytes, vf.getName(), relPath, null, rangeHeader, sendBody);
                return;
            }
        }

        // Fallback: check open SAF content:// or virtual documents in DocumentStore matching this path
        // so standalone SAF tabs can still be previewed over localhost.
        for (String openUri : docStore.getOpenUris()) {
            if (!UriNormalizer.isContentUri(openUri) && !openUri.startsWith("virtual://")) {
                continue;
            }
            TextSnapshot snapshot = docStore.getSnapshot(openUri);
            if (snapshot == null) {
                continue;
            }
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

            if (isBinary && (rangeHeader != null || fileLength > LARGE_FILE_STREAM_THRESHOLD)) {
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
            byte[] bytes = vfs.readBytes(vf);
            serveBytes(out, bytes, nameHint, contentUri, resolvedMime, rangeHeader, sendBody);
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
        boolean htmlDoc = isHtmlDocument(fileName, pathHint, lang);
        if (htmlDoc) {
            String injected = injectPreviewScripts(text, documentRoot);
            writeResponse(out, "200 OK", "text/html", injected.getBytes(StandardCharsets.UTF_8), sendBody);
            return;
        }

        String mimeType = resolveSnapshotMimeType(fileName, pathHint, lang);
        if ("application/javascript".equals(mimeType) || (fileName != null && fileName.endsWith(".js"))) {
            if (isNodeModulesJsPath(pathHint) || (documentRoot != null && pathHint.contains("node_modules"))) {
                File targetFile = documentRoot != null ? resolveFileWithinRoot(documentRoot, pathHint) : null;
                if (isCommonJsModule(text, targetFile, documentRoot)) {
                    String wrapped = wrapCommonJsToEsm(text);
                    writeResponse(out, "200 OK", "application/javascript", wrapped.getBytes(StandardCharsets.UTF_8), sendBody);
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
            String html = new String(rawBytes, StandardCharsets.UTF_8);
            String injected = injectPreviewScripts(html, documentRoot);
            writeResponse(out, "200 OK", "text/html", injected.getBytes(StandardCharsets.UTF_8), null, sendBody);
            return;
        }

        if ("application/javascript".equals(mimeType) || (fileName != null && fileName.endsWith(".js"))) {
            if (isNodeModulesJsPath(pathHint) || (documentRoot != null && pathHint.contains("node_modules"))) {
                String code = new String(rawBytes, StandardCharsets.UTF_8);
                File targetFile = documentRoot != null ? resolveFileWithinRoot(documentRoot, pathHint) : null;
                if (isCommonJsModule(code, targetFile, documentRoot)) {
                    String wrapped = wrapCommonJsToEsm(code);
                    writeResponse(out, "200 OK", "application/javascript", wrapped.getBytes(StandardCharsets.UTF_8), null, sendBody);
                    return;
                }
            }
        }

        boolean isBinary = isBinaryAsset(mimeType, fileName != null ? fileName : pathHint);
        if (isBinary && rangeHeader != null) {
            ByteRange range = parseByteRange(rangeHeader, rawBytes.length);
            if (range == INVALID_RANGE) {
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
        ByteRange range = null;
        if (rangeHeader != null) {
            range = parseByteRange(rangeHeader, fileLength);
            if (range == INVALID_RANGE) {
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
        ByteRange range = null;
        if (rangeHeader != null) {
            range = parseByteRange(rangeHeader, fileLength);
            if (range == INVALID_RANGE) {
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
    public static ByteRange parseByteRange(@Nullable String rangeHeader, long totalLength) {
        if (rangeHeader == null || !rangeHeader.startsWith("bytes=")) {
            return null;
        }
        if (totalLength <= 0) {
            return INVALID_RANGE;
        }
        String spec = rangeHeader.substring(6).trim();
        int comma = spec.indexOf(',');
        if (comma >= 0) {
            spec = spec.substring(0, comma).trim();
        }
        int dash = spec.indexOf('-');
        if (dash < 0) {
            return null;
        }
        try {
            long start;
            long end;
            if (dash == 0) {
                long suffix = Long.parseLong(spec.substring(1).trim());
                if (suffix <= 0) {
                    return INVALID_RANGE;
                }
                if (suffix >= totalLength) {
                    start = 0;
                } else {
                    start = totalLength - suffix;
                }
                end = totalLength - 1;
            } else if (dash == spec.length() - 1) {
                start = Long.parseLong(spec.substring(0, dash).trim());
                end = totalLength - 1;
            } else {
                start = Long.parseLong(spec.substring(0, dash).trim());
                end = Long.parseLong(spec.substring(dash + 1).trim());
            }

            if (start < 0 || start > end || start >= totalLength) {
                return INVALID_RANGE;
            }
            if (end >= totalLength) {
                end = totalLength - 1;
            }
            return new ByteRange(start, end, totalLength);
        } catch (NumberFormatException e) {
            return INVALID_RANGE;
        }
    }

    private static void writeRangeNotSatisfiable(@NonNull OutputStream out, long totalLength) throws IOException {
        String headers = "HTTP/1.1 416 Range Not Satisfiable\r\n"
                + "Content-Type: text/plain\r\n"
                + "Content-Range: bytes */" + totalLength + "\r\n"
                + "Content-Length: 0\r\n"
                + "Accept-Ranges: bytes\r\n"
                + HEADER_CACHE_CONTROL + ": " + CACHE_CONTROL_NO_CACHE + "\r\n"
                + HEADER_PRAGMA + ": " + PRAGMA_NO_CACHE + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n"
                + "\r\n";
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
                + HEADER_CACHE_CONTROL + ": " + CACHE_CONTROL_NO_CACHE + "\r\n"
                + HEADER_PRAGMA + ": " + PRAGMA_NO_CACHE + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n"
                + "\r\n";

        out.write(headers.getBytes(StandardCharsets.UTF_8));
        if (sendBody) {
            byte[] buf = new byte[8192];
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
                                                    @NonNull ByteRange range,
                                                    boolean sendBody) throws IOException {
        String contentTypeHeader = isUtf8TextMime(mimeType) ? (mimeType + "; charset=utf-8") : mimeType;
        long contentLength = range.getLength();
        String headers = "HTTP/1.1 206 Partial Content\r\n"
                + "Content-Type: " + contentTypeHeader + "\r\n"
                + "Content-Length: " + contentLength + "\r\n"
                + "Content-Range: " + range.toContentRangeHeader() + "\r\n"
                + "Accept-Ranges: bytes\r\n"
                + HEADER_CACHE_CONTROL + ": " + CACHE_CONTROL_NO_CACHE + "\r\n"
                + HEADER_PRAGMA + ": " + PRAGMA_NO_CACHE + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n"
                + "\r\n";

        out.write(headers.getBytes(StandardCharsets.UTF_8));
        if (sendBody && contentLength > 0) {
            byte[] buf = new byte[8192];
            long remaining = contentLength;
            while (remaining > 0) {
                int readLimit = (int) Math.min(buf.length, remaining);
                int n = in.read(buf, 0, readLimit);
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
                                               @NonNull ByteRange range,
                                               boolean sendBody) throws IOException {
        String contentTypeHeader = isUtf8TextMime(mimeType) ? (mimeType + "; charset=utf-8") : mimeType;
        long contentLength = range.getLength();
        String headers = "HTTP/1.1 " + statusLine + "\r\n"
                + "Content-Type: " + contentTypeHeader + "\r\n"
                + "Content-Length: " + contentLength + "\r\n"
                + "Content-Range: " + range.toContentRangeHeader() + "\r\n"
                + "Accept-Ranges: bytes\r\n"
                + HEADER_CACHE_CONTROL + ": " + CACHE_CONTROL_NO_CACHE + "\r\n"
                + HEADER_PRAGMA + ": " + PRAGMA_NO_CACHE + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n"
                + "\r\n";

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
        headers.append(HEADER_CACHE_CONTROL).append(": ").append(CACHE_CONTROL_NO_CACHE).append("\r\n")
                .append(HEADER_PRAGMA).append(": ").append(PRAGMA_NO_CACHE).append("\r\n")
                .append("Access-Control-Allow-Origin: *\r\n")
                .append("Connection: close\r\n")
                .append("\r\n");

        out.write(headers.toString().getBytes(StandardCharsets.UTF_8));
        if (sendBody && body.length > 0) {
            out.write(body);
        }
        out.flush();
    }

    // -------------------------------------------------------------------------
    // Preview Script & Import Map Injection Helpers (Shared with PreviewRequestHandler)
    // -------------------------------------------------------------------------

    private static final Pattern HEAD_TAG_PATTERN = Pattern.compile("<head(?:\\s[^>]*)?>", Pattern.CASE_INSENSITIVE);
    private static final Pattern DOCTYPE_PATTERN = Pattern.compile("<!DOCTYPE\\s+html[^>]*>", Pattern.CASE_INSENSITIVE);

    /**
     * Injects an auto-generated {@code <script type="importmap">} and the {@link VCodeConsoleBridge}
     * interception script into HTML responses immediately after the opening {@code <head>} tag
     * (or at the top of the document when {@code <head>} is absent).
     */
    @NonNull
    public static String injectPreviewScripts(@Nullable String html, @Nullable File projectRoot) {
        String source = html != null ? html : "";
        boolean hasConsoleBridge = source.contains("window.__vcode_console_injected__");
        boolean hasImportMap = source.contains("type=\"importmap\"")
                || source.contains("type='importmap'")
                || containsImportMapTag(source);

        if (hasConsoleBridge && hasImportMap) {
            return source;
        }

        StringBuilder injection = new StringBuilder();
        if (!hasImportMap) {
            String importMapJson = buildImportMapJson(projectRoot);
            injection.append("<script type=\"importmap\">\n")
                    .append(importMapJson)
                    .append("\n</script>\n");
        }
        if (!hasConsoleBridge) {
            injection.append("<script>")
                    .append(VCodeConsoleBridge.INJECTION_SCRIPT)
                    .append("</script>\n");
        }

        int insertIndex = findOpeningHeadTagEnd(source);
        if (insertIndex < 0) {
            Matcher doctypeMatcher = DOCTYPE_PATTERN.matcher(source);
            if (doctypeMatcher.find()) {
                insertIndex = doctypeMatcher.end();
                if (insertIndex < source.length() && source.charAt(insertIndex) == '\r') {
                    insertIndex++;
                }
                if (insertIndex < source.length() && source.charAt(insertIndex) == '\n') {
                    insertIndex++;
                }
            } else {
                insertIndex = 0;
            }
        }

        return source.substring(0, insertIndex)
                + injection
                + source.substring(insertIndex);
    }

    // -------------------------------------------------------------------------
    // Import Map Cache & State Management
    // -------------------------------------------------------------------------

    private static final Map<String, CachedImportMap> sImportMapCache = new ConcurrentHashMap<>();

    private static final class CachedImportMap {
        final long manifestCacheGeneration;
        final long packageJsonTimestamp;
        final long packageJsonLength;
        final int packageJsonDocVersion;
        final long lockFileTimestamp;
        final long lockFileLength;
        final int lockFileDocVersion;
        final Map<String, String> mappings;
        final String json;

        CachedImportMap(long manifestCacheGeneration,
                        long packageJsonTimestamp,
                        long packageJsonLength,
                        int packageJsonDocVersion,
                        long lockFileTimestamp,
                        long lockFileLength,
                        int lockFileDocVersion,
                        @NonNull Map<String, String> mappings,
                        @NonNull String json) {
            this.manifestCacheGeneration = manifestCacheGeneration;
            this.packageJsonTimestamp = packageJsonTimestamp;
            this.packageJsonLength = packageJsonLength;
            this.packageJsonDocVersion = packageJsonDocVersion;
            this.lockFileTimestamp = lockFileTimestamp;
            this.lockFileLength = lockFileLength;
            this.lockFileDocVersion = lockFileDocVersion;
            this.mappings = mappings;
            this.json = json;
        }

        boolean isValid(@NonNull File projectRoot) {
            long currentGen = PackageManifestCache.getInstance().getGeneration();
            if (this.manifestCacheGeneration != currentGen) {
                return false;
            }

            File pkgJson = new File(projectRoot, "package.json");
            long pkgMod = pkgJson.exists() ? pkgJson.lastModified() : -1L;
            long pkgLen = pkgJson.exists() ? pkgJson.length() : -1L;
            int pkgVer = getDocumentStoreVersion(pkgJson);
            if (this.packageJsonTimestamp != pkgMod
                    || this.packageJsonLength != pkgLen
                    || this.packageJsonDocVersion != pkgVer) {
                return false;
            }

            File lockFile = new File(projectRoot, "package-lock.json");
            long lockMod = lockFile.exists() ? lockFile.lastModified() : -1L;
            long lockLen = lockFile.exists() ? lockFile.length() : -1L;
            int lockVer = getDocumentStoreVersion(lockFile);
            return this.lockFileTimestamp == lockMod
                    && this.lockFileLength == lockLen
                    && this.lockFileDocVersion == lockVer;
        }
    }

    private static int getDocumentStoreVersion(@NonNull File file) {
        String key = UriNormalizer.normalize(file.getAbsolutePath());
        if (key != null && DocumentStore.getInstance().isDocumentOpen(key)) {
            TextSnapshot snap = DocumentStore.getInstance().getSnapshot(key);
            if (snap != null) {
                return snap.getVersion();
            }
        }
        return -1;
    }

    /**
     * Clears cached import maps for the specified project root, or across all workspaces if null.
     */
    public static void invalidateImportMapCache(@Nullable File projectRoot) {
        if (projectRoot == null) {
            sImportMapCache.clear();
        } else {
            sImportMapCache.remove(getCanonicalPath(projectRoot));
        }
    }

    /**
     * Clears all cached import maps in memory.
     */
    public static void clearImportMapCache() {
        sImportMapCache.clear();
    }

    /**
     * Builds the JSON payload for {@code <script type="importmap">} by scanning
     * {@code projectRoot/node_modules/}. Uses the in-memory cache when package manifests
     * and lockfiles are unchanged.
     */
    @NonNull
    public static String buildImportMapJson(@Nullable File projectRoot) {
        if (projectRoot == null) {
            return "{\"imports\":{}}";
        }
        String key = getCanonicalPath(projectRoot);
        CachedImportMap cached = sImportMapCache.get(key);
        if (cached != null && cached.isValid(projectRoot)) {
            return cached.json;
        }

        Map<String, String> imports = doScanNodeModulesImportMap(projectRoot);
        String json = formatImportMapJson(imports);

        long gen = PackageManifestCache.getInstance().getGeneration();
        File pkgJson = new File(projectRoot, "package.json");
        long pkgMod = pkgJson.exists() ? pkgJson.lastModified() : -1L;
        long pkgLen = pkgJson.exists() ? pkgJson.length() : -1L;
        int pkgVer = getDocumentStoreVersion(pkgJson);

        File lockFile = new File(projectRoot, "package-lock.json");
        long lockMod = lockFile.exists() ? lockFile.lastModified() : -1L;
        long lockLen = lockFile.exists() ? lockFile.length() : -1L;
        int lockVer = getDocumentStoreVersion(lockFile);

        sImportMapCache.put(key, new CachedImportMap(
                gen, pkgMod, pkgLen, pkgVer, lockMod, lockLen, lockVer, imports, json));
        return json;
    }

    @NonNull
    private static String formatImportMapJson(@NonNull Map<String, String> imports) {
        if (imports.isEmpty()) {
            return "{\"imports\":{}}";
        }
        StringBuilder sb = new StringBuilder("{\n  \"imports\": {\n");
        int idx = 0;
        int total = imports.size();
        for (Map.Entry<String, String> entry : imports.entrySet()) {
            sb.append("    ");
            appendJsonString(sb, entry.getKey());
            sb.append(": ");
            appendJsonString(sb, entry.getValue());
            if (++idx < total) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  }\n}");
        return sb.toString();
    }

    /**
     * Scans {@code projectRoot/node_modules/} for installed scoped and unscoped packages
     * and resolves each package's browser entry path, trailing-slash subpath prefix,
     * and explicit exports subpath mappings. Caches the result in memory per projectRoot.
     */
    @NonNull
    public static Map<String, String> scanNodeModulesImportMap(@Nullable File projectRoot) {
        if (projectRoot == null) {
            return Collections.emptyMap();
        }
        String key = getCanonicalPath(projectRoot);
        CachedImportMap cached = sImportMapCache.get(key);
        if (cached != null && cached.isValid(projectRoot)) {
            return cached.mappings;
        }

        buildImportMapJson(projectRoot);
        CachedImportMap updated = sImportMapCache.get(key);
        return updated != null ? updated.mappings : Collections.emptyMap();
    }

    @NonNull
    private static Map<String, String> doScanNodeModulesImportMap(@NonNull File projectRoot) {
        File nodeModulesDir = new File(projectRoot, "node_modules");
        if (!nodeModulesDir.isDirectory()) {
            return Collections.emptyMap();
        }

        File[] topEntries = nodeModulesDir.listFiles();
        if (topEntries == null || topEntries.length == 0) {
            return Collections.emptyMap();
        }
        Arrays.sort(topEntries, Comparator.comparing(File::getName));

        Map<String, String> importMap = new LinkedHashMap<>();
        for (File entry : topEntries) {
            if (!entry.isDirectory()) {
                continue;
            }
            String name = entry.getName();
            if (name.startsWith(".")) {
                continue;
            }

            if (name.startsWith("@")) {
                File[] scopedEntries = entry.listFiles();
                if (scopedEntries == null) {
                    continue;
                }
                Arrays.sort(scopedEntries, Comparator.comparing(File::getName));
                for (File scopedPkg : scopedEntries) {
                    if (!scopedPkg.isDirectory() || scopedPkg.getName().startsWith(".")) {
                        continue;
                    }
                    String pkgName = name + "/" + scopedPkg.getName();
                    addPackageMapping(importMap, pkgName, scopedPkg);
                }
            } else {
                addPackageMapping(importMap, name, entry);
            }
        }
        return Collections.unmodifiableMap(importMap);
    }

    private static void addPackageMapping(@NonNull Map<String, String> importMap,
                                          @NonNull String packageName,
                                          @NonNull File packageDir) {
        String entryRelPath = resolvePackageEntryRelativePath(packageDir);
        if (entryRelPath != null && !entryRelPath.isEmpty()) {
            // Root package mapping
            importMap.put(packageName, "/node_modules/" + packageName + "/" + entryRelPath);
        }

        // Emit any explicit subpath mappings declared in the package's "exports" field
        addSubpathExportsMappings(importMap, packageName, packageDir);

        // Fallback trailing-slash prefix mapping if "exports" did not define a custom "pkg/" prefix mapping
        if (!importMap.containsKey(packageName + "/")) {
            importMap.put(packageName + "/", "/node_modules/" + packageName + "/");
        }
    }

    private static void addSubpathExportsMappings(@NonNull Map<String, String> importMap,
                                                 @NonNull String packageName,
                                                 @NonNull File packageDir) {
        File pkgJsonFile = new File(packageDir, "package.json");
        String pkgJsonText = readPackageJsonText(pkgJsonFile);
        if (pkgJsonText == null || pkgJsonText.trim().isEmpty()) {
            return;
        }

        try {
            JSONObject json = new JSONObject(pkgJsonText);
            if (!json.has("exports") || json.isNull("exports")) {
                return;
            }
            Object exportsObj = json.get("exports");
            if (!(exportsObj instanceof JSONObject)) {
                return;
            }
            JSONObject expMap = (JSONObject) exportsObj;
            Iterator<String> keys = expMap.keys();
            while (keys.hasNext()) {
                String subKey = keys.next();
                if (subKey == null || ".".equals(subKey) || !subKey.startsWith("./")) {
                    continue;
                }
                String subpathName = subKey.substring(2);
                String targetCandidate = extractExportEntry(expMap.opt(subKey));
                if (targetCandidate == null || isDeclarationFile(targetCandidate)) {
                    continue;
                }
                String normalizedTarget = normalizeRelativeWithinPackage(targetCandidate);
                if (normalizedTarget == null || normalizedTarget.isEmpty()) {
                    continue;
                }

                if (subKey.endsWith("/*") && normalizedTarget.endsWith("/*")) {
                    // Wildcard subpath mapping: strip trailing '*' from both so both end in '/' per WHATWG spec
                    String keySub = subpathName.substring(0, subpathName.length() - 1);
                    String keyPrefix = packageName + "/" + keySub;
                    String targetDir = normalizedTarget.substring(0, normalizedTarget.length() - 1);
                    if (!targetDir.endsWith("/")) {
                        targetDir += "/";
                    }
                    importMap.put(keyPrefix, "/node_modules/" + packageName + "/" + targetDir);
                } else if (!subKey.contains("*") && !normalizedTarget.contains("*")) {
                    // Exact subpath mapping (e.g. "./feature": "./dist/feature.js")
                    importMap.put(packageName + "/" + subpathName, "/node_modules/" + packageName + "/" + normalizedTarget);
                }
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Resolves the entry file path relative to {@code packageDir} using {@code package.json}
     * ({@code "module"} -> ESM {@code "exports"} -> {@code "browser"} -> {@code "main"}) or
     * falling back to {@code index.mjs} / {@code index.js} if present.
     */
    @Nullable
    public static String resolvePackageEntryRelativePath(@NonNull File packageDir) {
        File pkgJsonFile = new File(packageDir, "package.json");
        String pkgJsonText = readPackageJsonText(pkgJsonFile);

        String manifestCandidate = null;
        if (pkgJsonText != null && !pkgJsonText.trim().isEmpty()) {
            try {
                JSONObject json = new JSONObject(pkgJsonText);
                manifestCandidate = optNonEmptyString(json, "module");
                if (manifestCandidate == null && !json.isNull("exports")) {
                    manifestCandidate = extractExportEntry(json.opt("exports"));
                }
                if (manifestCandidate == null && json.opt("browser") instanceof String) {
                    String browserEntry = ((String) json.opt("browser")).trim();
                    if (!browserEntry.isEmpty() && !isDeclarationFile(browserEntry)) {
                        manifestCandidate = browserEntry;
                    }
                }
                if (manifestCandidate == null) {
                    manifestCandidate = optNonEmptyString(json, "main");
                }
            } catch (Exception ignored) {
            }
        }

        if (manifestCandidate != null && !isDeclarationFile(manifestCandidate)) {
            String resolved = resolveManifestCandidate(packageDir, manifestCandidate);
            if (resolved != null) {
                return resolved;
            }
        }

        // Only auto-fallback when package.json wasn't an explicit declaration-only package (like @types/*)
        if (packageFileExists(packageDir, "index.mjs")) {
            return "index.mjs";
        }
        if (packageFileExists(packageDir, "index.js")) {
            return "index.js";
        }
        return null;
    }

    @Nullable
    private static String readPackageJsonText(@NonNull File pkgJsonFile) {
        DefaultVirtualFileSystem vfs = DefaultVirtualFileSystem.getInstance();
        String key = UriNormalizer.normalize(pkgJsonFile.getAbsolutePath());
        if (key != null && DocumentStore.getInstance().isDocumentOpen(key)) {
            TextSnapshot snap = DocumentStore.getInstance().getSnapshot(key);
            if (snap != null) {
                return snap.getText();
            }
        }
        if (!pkgJsonFile.isFile()) {
            return null;
        }
        VirtualFile vf = vfs.findFile(pkgJsonFile.getAbsolutePath());
        if (vf != null && !vf.isDirectory() && vfs.exists(vf)) {
            return vfs.readText(vf).toString();
        }
        return null;
    }

    @Nullable
    private static String optNonEmptyString(@NonNull JSONObject obj, @NonNull String key) {
        if (!obj.has(key) || obj.isNull(key)) {
            return null;
        }
        Object raw = obj.opt(key);
        if (!(raw instanceof String)) {
            return null;
        }
        String trimmed = ((String) raw).trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    @Nullable
    private static String extractExportEntry(@Nullable Object value) {
        if (value == null || value == JSONObject.NULL) {
            return null;
        }
        if (value instanceof String) {
            String s = ((String) value).trim();
            return (s.isEmpty() || isDeclarationFile(s)) ? null : s;
        }
        if (value instanceof JSONObject) {
            JSONObject obj = (JSONObject) value;
            if (obj.has(".")) {
                return extractExportEntry(obj.opt("."));
            }
            String[] conditionPriority = {"browser", "import", "module", "default"};
            for (String condition : conditionPriority) {
                if (obj.has(condition) && !obj.isNull(condition)) {
                    String resolved = extractExportEntry(obj.opt(condition));
                    if (resolved != null) {
                        return resolved;
                    }
                }
            }
        }
        if (value instanceof JSONArray) {
            JSONArray arr = (JSONArray) value;
            for (int i = 0; i < arr.length(); i++) {
                String resolved = extractExportEntry(arr.opt(i));
                if (resolved != null) {
                    return resolved;
                }
            }
        }
        return null;
    }

    @Nullable
    private static String resolveManifestCandidate(@NonNull File packageDir, @NonNull String rawCandidate) {
        String normalized = normalizeRelativeWithinPackage(rawCandidate);
        if (normalized == null) {
            return null;
        }
        if (isDeclarationFile(normalized)) {
            return null;
        }

        if (!normalized.isEmpty()) {
            if (packageFileExists(packageDir, normalized)) {
                return normalized;
            }
            File target = new File(packageDir, normalized);
            if (target.isDirectory()) {
                if (packageFileExists(packageDir, normalized + "/index.mjs")) {
                    return normalized + "/index.mjs";
                }
                if (packageFileExists(packageDir, normalized + "/index.js")) {
                    return normalized + "/index.js";
                }
            } else {
                if (packageFileExists(packageDir, normalized + ".mjs")) {
                    return normalized + ".mjs";
                }
                if (packageFileExists(packageDir, normalized + ".js")) {
                    return normalized + ".js";
                }
                if (packageFileExists(packageDir, normalized + "/index.mjs")) {
                    return normalized + "/index.mjs";
                }
                if (packageFileExists(packageDir, normalized + "/index.js")) {
                    return normalized + "/index.js";
                }
            }
            // Keep explicit JS file paths declared by package.json even when a minimal test fixture
            // only writes package.json without materializing the target bundle on disk.
            String lower = normalized.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".js") || lower.endsWith(".mjs") || lower.endsWith(".cjs")) {
                return normalized;
            }
        }
        return null;
    }

    private static boolean packageFileExists(@NonNull File packageDir, @NonNull String relPath) {
        File f = new File(packageDir, relPath);
        if (f.isFile()) {
            return true;
        }
        String key = UriNormalizer.normalize(f.getAbsolutePath());
        return key != null && DocumentStore.getInstance().isDocumentOpen(key);
    }

    @Nullable
    private static String normalizeRelativeWithinPackage(@NonNull String rawPath) {
        String cleaned = rawPath.replace('\\', '/').trim();
        while (cleaned.startsWith("./")) {
            cleaned = cleaned.substring(2);
        }
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        String[] parts = cleaned.split("/");
        List<String> stack = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                if (stack.isEmpty()) {
                    return null;
                }
                stack.remove(stack.size() - 1);
            } else {
                stack.add(part);
            }
        }
        if (stack.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < stack.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(stack.get(i));
        }
        return sb.toString();
    }

    private static boolean isDeclarationFile(@NonNull String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".d.ts") || lower.endsWith(".d.mts") || lower.endsWith(".d.cts");
    }

    /**
     * Scans HTML left-to-right for the opening {@code <head>} tag while skipping comments,
     * ignoring similar tags like {@code <header>}, and respecting quoted attribute values.
     */
    private static int findOpeningHeadTagEnd(@NonNull String html) {
        int len = html.length();
        int i = 0;
        while (i < len) {
            int lt = html.indexOf('<', i);
            if (lt < 0) {
                return -1;
            }
            if (html.regionMatches(lt, "<!--", 0, 4)) {
                int commentEnd = html.indexOf("-->", lt + 4);
                if (commentEnd < 0) {
                    return -1;
                }
                i = commentEnd + 3;
                continue;
            }
            if (lt + 5 <= len && html.regionMatches(true, lt, "<head", 0, 5)) {
                if (lt + 5 == len) {
                    return -1;
                }
                char next = html.charAt(lt + 5);
                if (next == '>' || next == '/' || Character.isWhitespace(next)) {
                    int cursor = lt + 5;
                    char quote = 0;
                    while (cursor < len) {
                        char c = html.charAt(cursor);
                        if (quote != 0) {
                            if (c == quote) {
                                quote = 0;
                            }
                        } else if (c == '"' || c == '\'') {
                            quote = c;
                        } else if (c == '>') {
                            return cursor + 1;
                        }
                        cursor++;
                    }
                    return -1;
                }
            }
            i = lt + 1;
        }
        return -1;
    }

    private static boolean containsImportMapTag(@NonNull String html) {
        String lower = html.toLowerCase(Locale.ROOT);
        return lower.contains("type=\"importmap\"") || lower.contains("type='importmap'");
    }

    private static void appendJsonString(@NonNull StringBuilder sb, @NonNull String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '<':
                    sb.append("\\u003c");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        sb.append('"');
    }

    // -------------------------------------------------------------------------
    // URI, Path & MIME Helpers
    // -------------------------------------------------------------------------

    /**
     * Resolves the MIME type for the requested file path or filename.
     */
    @NonNull
    public static String getMimeType(@Nullable String path) {
        if (path == null) return "text/plain";
        String lower = path.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        if (q >= 0) lower = lower.substring(0, q);
        int h = lower.indexOf('#');
        if (h >= 0) lower = lower.substring(0, h);

        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html";
        if (lower.endsWith(".css")) return "text/css";
        if (lower.endsWith(".js") || lower.endsWith(".mjs") || lower.endsWith(".cjs")) {
            return "application/javascript";
        }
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

    public static boolean isUtf8TextMime(@Nullable String mimeType) {
        if (mimeType == null) return false;
        String lower = mimeType.toLowerCase(Locale.ROOT);
        return lower.startsWith("text/")
                || "application/javascript".equals(lower)
                || "application/json".equals(lower)
                || "image/svg+xml".equals(lower);
    }

    public static boolean isHtmlDocument(@Nullable String fileName,
                                         @Nullable String pathOrUri,
                                         @Nullable String languageId) {
        if ("html".equalsIgnoreCase(languageId)) {
            return true;
        }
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
    public static String resolveSnapshotMimeType(@Nullable String fileName,
                                                 @NonNull String pathHint,
                                                 @Nullable String languageId) {
        if ("html".equalsIgnoreCase(languageId)) {
            return "text/html";
        }
        if ("javascript".equalsIgnoreCase(languageId) || "typescript".equalsIgnoreCase(languageId)) {
            String byExt = getMimeType(fileName != null ? fileName : pathHint);
            return "text/plain".equals(byExt) ? "application/javascript" : byExt;
        }
        if ("css".equalsIgnoreCase(languageId)) {
            return "text/css";
        }
        if ("json".equalsIgnoreCase(languageId)) {
            return "application/json";
        }
        if ("svg".equalsIgnoreCase(languageId) || "xml".equalsIgnoreCase(languageId)) {
            String byExt = getMimeType(fileName != null ? fileName : pathHint);
            if (!"text/plain".equals(byExt)) {
                return byExt;
            }
        }
        return getMimeType(fileName != null ? fileName : pathHint);
    }

    @NonNull
    public static String resolveContentMimeType(@Nullable String fileName,
                                                @NonNull String contentUri,
                                                @Nullable String languageId) {
        if (languageId != null && !"plaintext".equalsIgnoreCase(languageId)) {
            String fromLang = resolveSnapshotMimeType(fileName, contentUri, languageId);
            if (!"text/plain".equals(fromLang)) {
                return fromLang;
            }
        }
        if (fileName != null && fileName.contains(".")) {
            return getMimeType(fileName);
        }
        try {
            SafContentPort safPort = SafContentPort.Global.get();
            String resolverType = safPort != null ? safPort.getMimeType(VfsUri.parse(contentUri)) : null;
            if (resolverType != null && !resolverType.isEmpty()) {
                return resolverType;
            }
        } catch (Throwable ignored) {
        }
        return getMimeType(fileName != null ? fileName : contentUri);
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

        // Preserve SAF content:// provider encodings verbatim when passed as /content://...
        if (UriNormalizer.isContentUri(rawPath)) {
            return new ParsedTarget("", rawPath);
        }
        if (rawPath.startsWith("/") && UriNormalizer.isContentUri(rawPath.substring(1))) {
            return new ParsedTarget("", rawPath.substring(1));
        }

        String decodedPath = decodePathComponent(rawPath);
        return new ParsedTarget(decodedPath, null);
    }

    @Nullable
    private static String extractQueryParam(@NonNull String rawQuery, @NonNull String targetKey) {
        String[] pairs = rawQuery.split("&");
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String key = decodePathComponent(pair.substring(0, eq));
            if (targetKey.equals(key)) {
                String rawValue = pair.substring(eq + 1);
                // Keep raw content:// URIs intact so provider tokens like %3A aren't decoded away;
                // only decode when the scheme itself was percent-encoded (content%3A%2F%2F...).
                if (UriNormalizer.isContentUri(rawValue)) {
                    return rawValue;
                }
                return decodePathComponent(rawValue);
            }
        }
        return null;
    }

    @NonNull
    private static String decodePathComponent(@NonNull String raw) {
        if (raw.indexOf('%') < 0) {
            return raw;
        }
        try {
            return URLDecoder.decode(raw.replace("+", "%2B"), StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return raw;
        }
    }

    @Nullable
    private static String normalizeRelativePath(@NonNull String rawPath) {
        String cleaned = rawPath.replace('\\', '/');
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.isEmpty()) {
            return "";
        }
        boolean trailingSlash = cleaned.endsWith("/");
        String[] parts = cleaned.split("/");
        List<String> segments = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                if (segments.isEmpty()) {
                    return null;
                }
                segments.remove(segments.size() - 1);
            } else {
                segments.add(part);
            }
        }
        if (segments.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segments.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(segments.get(i));
        }
        if (trailingSlash) {
            sb.append('/');
        }
        return sb.toString();
    }

    @Nullable
    private static String extractLastPathSegment(@NonNull String uriString) {
        try {
            String decoded = VfsUri.parse(uriString).getLastPathSegment();
            if (decoded != null && !decoded.isEmpty()) {
                int slash = decoded.lastIndexOf('/');
                if (slash >= 0 && slash < decoded.length() - 1) {
                    return decoded.substring(slash + 1);
                }
                int colon = decoded.lastIndexOf(':');
                if (colon >= 0 && colon < decoded.length() - 1) {
                    return decoded.substring(colon + 1);
                }
                return decoded;
            }
        } catch (Throwable ignored) {
        }
        int slash = uriString.lastIndexOf('/');
        return (slash >= 0 && slash < uriString.length() - 1) ? uriString.substring(slash + 1) : uriString;
    }

    // -------------------------------------------------------------------------
    // CommonJS-to-ESM Transpilation & Binary Streaming Helpers
    // -------------------------------------------------------------------------

    private static final Pattern ESM_EXPORT_PATTERN = Pattern.compile("(?m)^\\s*export(?:\\s+|\\{|\\*)");
    private static final Pattern ESM_IMPORT_PATTERN = Pattern.compile("(?m)^\\s*import(?:\\s+|\\{|\\*|['\"])");
    private static final Pattern CJS_EXPORTS_INDICATOR_PATTERN = Pattern.compile("\\b(?:module\\.exports|exports\\.)");
    private static final Pattern STATIC_NAMED_EXPORT_PATTERN =
            Pattern.compile("(?:^|[^\\w$.])(?:module\\.)?exports\\.([a-zA-Z_$][a-zA-Z0-9_$]*)\\s*=(?!=)");
    private static final Pattern OBJECT_LITERAL_EXPORTS_PATTERN =
            Pattern.compile("(?:^|[^\\w$.])(?:module\\.)?exports\\s*=\\s*\\{([^}]+)\\}");
    private static final Pattern OBJECT_KEY_PATTERN =
            Pattern.compile("(?:^|[,{\\s])(?:([a-zA-Z_$][a-zA-Z0-9_$]*)|['\"]([a-zA-Z_$][a-zA-Z0-9_$]*)['\"])\\s*(?::|(?=[,}])|\\()");

    private static final Set<String> RESERVED_JS_WORDS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "break", "case", "catch", "class", "const", "continue", "debugger", "default",
            "delete", "do", "else", "export", "extends", "finally", "for", "function",
            "if", "import", "in", "instanceof", "new", "return", "super", "switch",
            "this", "throw", "try", "typeof", "var", "void", "while", "with", "yield",
            "enum", "implements", "interface", "let", "package", "private", "protected",
            "public", "static", "await", "abstract", "boolean", "byte", "char", "double",
            "final", "float", "goto", "int", "long", "native", "short", "synchronized",
            "throws", "transient", "volatile", "null", "true", "false", "NaN", "undefined"
    )));

    /**
     * Determines whether the given JavaScript source from node_modules is a CommonJS module
     * that should be wrapped in an ESM compatibility shim.
     */
    public static boolean isCommonJsModule(@NonNull String code,
                                           @Nullable File jsFile,
                                           @Nullable File projectRoot) {
        if (jsFile != null) {
            String fileName = jsFile.getName().toLowerCase(Locale.ROOT);
            if (fileName.endsWith(".mjs")) {
                return false;
            }
            File pkgJson = findEnclosingPackageJson(jsFile, projectRoot);
            if (pkgJson != null && pkgJson.isFile()) {
                String pkgText = readPackageJsonText(pkgJson);
                if (pkgText != null && !pkgText.trim().isEmpty()) {
                    try {
                        JSONObject json = new JSONObject(pkgText);
                        if ("module".equalsIgnoreCase(json.optString("type", null))) {
                            return false;
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        if (ESM_EXPORT_PATTERN.matcher(code).find() || ESM_IMPORT_PATTERN.matcher(code).find()) {
            return false;
        }

        return CJS_EXPORTS_INDICATOR_PATTERN.matcher(code).find();
    }

    /**
     * Finds the nearest enclosing package.json by walking up the directory tree
     * until reaching node_modules root or the project root.
     */
    @Nullable
    public static File findEnclosingPackageJson(@NonNull File target, @Nullable File projectRoot) {
        File dir = target.isDirectory() ? target : target.getParentFile();
        while (dir != null) {
            File candidate = new File(dir, "package.json");
            if (candidate.isFile()) {
                return candidate;
            }
            if ("node_modules".equals(dir.getName())) {
                break;
            }
            if (projectRoot != null && dir.equals(projectRoot)) {
                break;
            }
            dir = dir.getParentFile();
        }
        return null;
    }

    /**
     * Wraps a CommonJS source string into a browser-executable ES module compatibility shim.
     */
    @NonNull
    public static String wrapCommonJsToEsm(@NonNull String cjsCode) {
        Set<String> namedExports = findStaticNamedExports(cjsCode);

        StringBuilder sb = new StringBuilder(cjsCode.length() + 512);
        sb.append("const __vcode_module = { exports: {} };\n");
        sb.append("const __vcode_exports = __vcode_module.exports;\n");
        sb.append("function __vcode_require(id) { return undefined; }\n");
        sb.append("(function(module, exports, require, process) {\n");
        sb.append(cjsCode);
        if (!cjsCode.endsWith("\n")) {
            sb.append('\n');
        }
        sb.append("})(__vcode_module, __vcode_exports, __vcode_require, { env: { NODE_ENV: 'development' } });\n");
        sb.append("export default __vcode_module.exports;\n");

        for (String named : namedExports) {
            sb.append("export const ")
                    .append(named)
                    .append(" = (__vcode_module.exports != null ? __vcode_module.exports.")
                    .append(named)
                    .append(" : undefined);\n");
        }

        return sb.toString();
    }

    /**
     * Scans CommonJS code for static property assignments like exports.foo = ... or module.exports.foo = ...,
     * as well as simple object-literal keys from module.exports = { key1, key2: val, ... }.
     */
    @NonNull
    public static Set<String> findStaticNamedExports(@NonNull String code) {
        Set<String> names = new LinkedHashSet<>();

        // 1. Direct assignments: exports.foo = ... or module.exports.foo = ...
        Matcher directMatcher = STATIC_NAMED_EXPORT_PATTERN.matcher(code);
        while (directMatcher.find()) {
            String name = directMatcher.group(1);
            if (name != null && !name.isEmpty() && !RESERVED_JS_WORDS.contains(name)) {
                names.add(name);
            }
        }

        // 2. Object literal assignments: module.exports = { key1, key2: val, ... }
        Matcher objMatcher = OBJECT_LITERAL_EXPORTS_PATTERN.matcher(code);
        while (objMatcher.find()) {
            String body = objMatcher.group(1);
            if (body != null) {
                Matcher keyMatcher = OBJECT_KEY_PATTERN.matcher(body);
                while (keyMatcher.find()) {
                    String name = keyMatcher.group(1);
                    if (name == null || name.isEmpty()) {
                        name = keyMatcher.group(2);
                    }
                    if (name != null && !name.isEmpty() && !RESERVED_JS_WORDS.contains(name)) {
                        names.add(name);
                    }
                }
            }
        }

        return names;
    }

    public static boolean isNodeModulesJsPath(@Nullable String path) {
        if (path == null) return false;
        String lower = path.replace('\\', '/').toLowerCase(Locale.ROOT);
        return (lower.contains("/node_modules/") || lower.startsWith("node_modules/"))
                && (lower.endsWith(".js") || lower.endsWith(".cjs"));
    }

    public static boolean isBinaryAsset(@Nullable String mimeType, @Nullable String fileName) {
        if (mimeType != null) {
            String lower = mimeType.toLowerCase(Locale.ROOT);
            if (lower.startsWith("video/")
                    || lower.startsWith("audio/")
                    || lower.startsWith("font/")
                    || "application/wasm".equals(lower)
                    || "application/octet-stream".equals(lower)) {
                return true;
            }
            if (lower.startsWith("image/") && !"image/svg+xml".equals(lower)) {
                return true;
            }
        }
        if (fileName != null) {
            String lower = fileName.toLowerCase(Locale.ROOT);
            return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                    || lower.endsWith(".gif") || lower.endsWith(".webp") || lower.endsWith(".ico")
                    || lower.endsWith(".mp4") || lower.endsWith(".webm") || lower.endsWith(".ogg")
                    || lower.endsWith(".mp3") || lower.endsWith(".wav") || lower.endsWith(".flac")
                    || lower.endsWith(".wasm")
                    || lower.endsWith(".woff") || lower.endsWith(".woff2") || lower.endsWith(".ttf") || lower.endsWith(".otf");
        }
        return false;
    }

    @Nullable
    private static File resolveFileWithinRoot(@NonNull File root, @NonNull String pathHint) {
        String rel = normalizeRelativePath(pathHint);
        return rel != null ? new File(root, rel) : null;
    }

    @NonNull
    public static String getCanonicalPath(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (Exception e) {
            return file.getAbsolutePath();
        }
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
