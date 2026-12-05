package com.cocode.vcode.ide.core.diagnostic;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.IVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Diagnostic rule validating that relative file links and images in Markdown documents
 * resolve to actual existing files within the workspace via {@link IVirtualFileSystem}.
 */
public class MarkdownBrokenLinkRule implements DiagnosticRule {

    public static final String ID = "markdown-broken-link";

    private static final Pattern INLINE_LINK_PATTERN = Pattern.compile("(?<!!)\\[([^\\]]+)\\]\\(([^)]*)\\)");
    private static final Pattern INLINE_IMAGE_PATTERN = Pattern.compile("!\\[([^\\]]*)\\]\\(([^)]*)\\)");

    private final IVirtualFileSystem vfs;

    public MarkdownBrokenLinkRule() {
        this(DefaultVirtualFileSystem.getInstance());
    }

    public MarkdownBrokenLinkRule(@NonNull IVirtualFileSystem vfs) {
        this.vfs = vfs;
    }

    @NonNull
    @Override
    public String getId() {
        return ID;
    }

    @NonNull
    @Override
    public String[] getSupportedLanguages() {
        return new String[]{"markdown"};
    }

    @NonNull
    @Override
    public DiagnosticLane getLane() {
        return DiagnosticLane.SLOW;
    }

    @Override
    public void check(@NonNull VirtualFile file,
                      @NonNull IndexedParseState state,
                      @NonNull DiagnosticCollector out,
                      @Nullable CancellationToken token) {
        if (!(state instanceof ParseResult)) return;
        ParseResult parse = (ParseResult) state;
        String text = parse.source;
        if (text == null || text.trim().isEmpty()) return;

        // 1. Validate inline links [text](path)
        Matcher lm = INLINE_LINK_PATTERN.matcher(text);
        while (lm.find()) {
            if (token != null && token.isCancelled()) return;
            String rawTarget = lm.group(2).trim();
            validateLinkTarget(file, text, lm.start(), lm.end(), rawTarget, false, out);
        }

        // 2. Validate inline images ![alt](path)
        Matcher im = INLINE_IMAGE_PATTERN.matcher(text);
        while (im.find()) {
            if (token != null && token.isCancelled()) return;
            String rawTarget = im.group(2).trim();
            validateLinkTarget(file, text, im.start(), im.end(), rawTarget, true, out);
        }
    }

    private void validateLinkTarget(@NonNull VirtualFile file,
                                    @NonNull String text,
                                    int matchStart,
                                    int matchEnd,
                                    @NonNull String rawTarget,
                                    boolean isImage,
                                    @NonNull DiagnosticCollector out) {
        if (rawTarget.isEmpty()) return;
        if (rawTarget.startsWith("#")) return; // Heading anchor, handled separately
        if (rawTarget.startsWith("http://") || rawTarget.startsWith("https://")
                || rawTarget.startsWith("mailto:") || rawTarget.startsWith("data:")
                || rawTarget.startsWith("ftp:") || rawTarget.startsWith("tel:")) {
            return; // Web or protocol URI
        }

        String filePath = rawTarget.split("\\s+")[0];
        int hashIdx = filePath.indexOf('#');
        if (hashIdx != -1) {
            filePath = filePath.substring(0, hashIdx);
        }
        int queryIdx = filePath.indexOf('?');
        if (queryIdx != -1) {
            filePath = filePath.substring(0, queryIdx);
        }
        if (filePath.isEmpty()) return;

        VirtualFile targetFile = resolveRelativeFile(file, filePath);
        boolean exists = (targetFile != null && vfs.exists(targetFile));

        if (!exists) {
            Map<String, Object> data = new HashMap<>();
            data.put("targetPath", filePath);
            data.put("missingFile", true);

            String kindStr = isImage ? "image " : "";
            out.report(new Diagnostic(
                    SyntaxErrorRule.toRange(text, matchStart, matchEnd),
                    DiagnosticSeverity.WARNING,
                    "MD_BROKEN_LINK",
                    "markdown",
                    "Broken " + kindStr + "link: target file '" + filePath + "' does not exist",
                    null,
                    data
            ));
        }
    }

    @Nullable
    private VirtualFile resolveRelativeFile(@NonNull VirtualFile currentFile, @NonNull String relativePath) {
        String basePath = currentFile.getPath();
        if (basePath.startsWith("file://")) {
            basePath = basePath.substring(7);
        }
        File currentJavaFile = new File(basePath);
        File parentDir = currentJavaFile.getParentFile();
        if (parentDir != null) {
            File resolved = new File(parentDir, relativePath);
            return vfs.findFile(resolved.getAbsolutePath());
        }
        return vfs.findFile(relativePath);
    }
}
