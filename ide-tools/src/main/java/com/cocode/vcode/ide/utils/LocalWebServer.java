package com.cocode.vcode.ide.utils;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.util.Map;
import java.util.Set;

/**
 * Facade for the embedded loopback preview HTTP server, delegating to {@link LoopbackHttpServer},
 * {@link ImportMapResolver}, {@link CjsToEsmTransformer}, and {@link PreviewHtmlInjector}.
 */
public class LocalWebServer {

    public static final String HEADER_CACHE_CONTROL = "Cache-Control";
    public static final String CACHE_CONTROL_NO_CACHE = "no-store, no-cache, must-revalidate, max-age=0";
    public static final String HEADER_PRAGMA = "Pragma";
    public static final String PRAGMA_NO_CACHE = "no-cache";

    public static final long LARGE_FILE_STREAM_THRESHOLD = 1024 * 1024;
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

    private final LoopbackHttpServer httpServer;

    public LocalWebServer(@Nullable File documentRoot) {
        this.httpServer = new LoopbackHttpServer(documentRoot);
    }

    public void setRestrictedSingleFile(@Nullable File file) {
        httpServer.setRestrictedSingleFile(file);
    }

    public boolean isRunning() { return httpServer.isRunning(); }
    public int getPort() { return httpServer.getPort(); }
    public void start() { httpServer.start(); }
    public void stop() { httpServer.stop(); }
    public String getUrl(String fileName) { return httpServer.getUrl(fileName); }

    @Nullable
    public static ByteRange parseByteRange(@Nullable String rangeHeader, long totalLength) {
        return LoopbackHttpServer.parseByteRange(rangeHeader, totalLength);
    }

    @NonNull
    public static String injectPreviewScripts(@Nullable String html, @Nullable File projectRoot) {
        return PreviewHtmlInjector.injectPreviewScripts(html, projectRoot);
    }

    public static void invalidateImportMapCache(@Nullable File projectRoot) {
        ImportMapResolver.invalidateImportMapCache(projectRoot);
    }

    public static void clearImportMapCache() {
        ImportMapResolver.clearImportMapCache();
    }

    @NonNull
    public static String buildImportMapJson(@Nullable File projectRoot) {
        return ImportMapResolver.buildImportMapJson(projectRoot);
    }

    @NonNull
    public static Map<String, String> scanNodeModulesImportMap(@Nullable File projectRoot) {
        return ImportMapResolver.scanNodeModulesImportMap(projectRoot);
    }

    @Nullable
    public static String resolvePackageEntryRelativePath(@NonNull File packageDir) {
        return ImportMapResolver.resolvePackageEntryRelativePath(packageDir);
    }

    @NonNull public static String getMimeType(@Nullable String path) { return LoopbackHttpServer.getMimeType(path); }
    public static boolean isUtf8TextMime(@Nullable String mimeType) { return LoopbackHttpServer.isUtf8TextMime(mimeType); }

    public static boolean isHtmlDocument(@Nullable String fileName,
                                         @Nullable String pathOrUri,
                                         @Nullable String languageId) {
        return LoopbackHttpServer.isHtmlDocument(fileName, pathOrUri, languageId);
    }

    @NonNull
    public static String resolveSnapshotMimeType(@Nullable String fileName,
                                                 @NonNull String pathHint,
                                                 @Nullable String languageId) {
        return LoopbackHttpServer.resolveSnapshotMimeType(fileName, pathHint, languageId);
    }

    @NonNull
    public static String resolveContentMimeType(@Nullable String fileName,
                                                @NonNull String contentUri,
                                                @Nullable String languageId) {
        return LoopbackHttpServer.resolveContentMimeType(fileName, contentUri, languageId);
    }

    public static boolean isCommonJsModule(@NonNull String code, @Nullable File jsFile, @Nullable File projectRoot) {
        return CjsToEsmTransformer.isCommonJsModule(code, jsFile, projectRoot);
    }

    @Nullable
    public static File findEnclosingPackageJson(@NonNull File target, @Nullable File projectRoot) {
        return CjsToEsmTransformer.findEnclosingPackageJson(target, projectRoot);
    }

    @NonNull
    public static String wrapCommonJsToEsm(@NonNull String cjsCode) {
        return CjsToEsmTransformer.wrapCommonJsToEsm(cjsCode);
    }

    @NonNull
    public static Set<String> findStaticNamedExports(@NonNull String code) {
        return CjsToEsmTransformer.findStaticNamedExports(code);
    }

    public static boolean isNodeModulesJsPath(@Nullable String path) {
        return CjsToEsmTransformer.isNodeModulesJsPath(path);
    }

    public static boolean isBinaryAsset(@Nullable String mimeType, @Nullable String fileName) {
        return LoopbackHttpServer.isBinaryAsset(mimeType, fileName);
    }

    @NonNull
    public static String getCanonicalPath(@NonNull File file) {
        return ImportMapResolver.getCanonicalPath(file);
    }
}
