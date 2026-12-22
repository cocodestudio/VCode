package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.util.List;

/**
 * Immutable snapshot of an external classic {@code <script src="...">} source file
 * passed from HTML completion routing into the JS/TS completion pipeline.
 *
 * <p>Stores the live editor buffer text (or disk fallback) alongside a content hash
 * so analysis caches invalidate immediately on unsaved edits to linked scripts.
 */
public final class LinkedScriptSource {

    public static final int MAX_LINKED_SCRIPTS = 16;
    public static final int MAX_LINKED_SCRIPT_BYTES = 512 * 1024;

    private final String canonicalPath;
    private final File file;
    private final String content;
    private final int contentHash;
    private final boolean isTypeScript;

    public LinkedScriptSource(@NonNull String canonicalPath,
                              @NonNull File file,
                              @NonNull String content,
                              int contentHash,
                              boolean isTypeScript) {
        this.canonicalPath = canonicalPath;
        this.file = file;
        this.content = content;
        this.contentHash = contentHash;
        this.isTypeScript = isTypeScript;
    }

    public LinkedScriptSource(@NonNull String canonicalPath,
                              @NonNull File file,
                              @NonNull String content,
                              boolean isTypeScript) {
        this(canonicalPath, file, content, computeContentHash(content), isTypeScript);
    }

    @NonNull
    public String getCanonicalPath() {
        return canonicalPath;
    }

    @NonNull
    public File getFile() {
        return file;
    }

    @NonNull
    public String getContent() {
        return content;
    }

    public int getContentHash() {
        return contentHash;
    }

    public boolean isTypeScript() {
        return isTypeScript;
    }

    public static int computeContentHash(@Nullable String content) {
        if (content == null) return 0;
        return content.hashCode() ^ (content.length() << 16);
    }

    public static int computeFingerprint(@Nullable List<LinkedScriptSource> scripts) {
        if (scripts == null || scripts.isEmpty()) return 0;
        int h = 17;
        for (LinkedScriptSource s : scripts) {
            if (s == null) continue;
            h = 31 * h + s.canonicalPath.hashCode();
            h = 31 * h + s.contentHash;
            h = 31 * h + (s.isTypeScript ? 1 : 0);
        }
        return h;
    }
}
