package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Reference-counted immutable snapshot of a document's authoritative Concrete Syntax Tree (CST).
 *
 * <p>Starts with {@code refCount == 1} owned by {@link SyntaxTreeManager}'s slot. Consumers
 * obtain a {@link CstLease} via {@link #acquire()} and release it deterministically via
 * try-with-resources; native memory is deleted only when {@code refCount} reaches {@code 0}.
 */
public final class CstHandle {

    private static final AtomicInteger ACTIVE_HANDLE_COUNT = new AtomicInteger(0);
    private static final AtomicLong NEXT_HANDLE_ID = new AtomicLong(1L);

    private final long handleId;
    private final long nativeTreePtr;
    private final long documentVersion;
    private final String uri;
    private final String languageId;
    private final TextSnapshot snapshot;
    private final int textLength;
    private final int textHash;
    private final boolean incremental;
    private final List<EmbeddedSubTree> embeddedTrees;
    private final AtomicInteger refCount = new AtomicInteger(1);
    private final AtomicBoolean disposed = new AtomicBoolean(false);

    private final Object projectionLock = new Object();
    @Nullable
    private volatile JsSyntaxTree projectedJsTree;
    @Nullable
    private volatile ScopeTree projectedScopeTree;
    private volatile boolean projectionAttempted = false;

    public CstHandle(long nativeTreePtr,
                     long documentVersion,
                     @NonNull String uri,
                     @NonNull String languageId,
                     @NonNull TextSnapshot snapshot,
                     int textLength,
                     int textHash,
                     @Nullable List<EmbeddedSubTree> embeddedTrees) {
        this(nativeTreePtr, documentVersion, uri, languageId, snapshot,
                textLength, textHash, false, embeddedTrees);
    }

    public CstHandle(long nativeTreePtr,
                     long documentVersion,
                     @NonNull String uri,
                     @NonNull String languageId,
                     @NonNull TextSnapshot snapshot,
                     int textLength,
                     int textHash,
                     boolean incremental,
                     @Nullable List<EmbeddedSubTree> embeddedTrees) {
        this.handleId = NEXT_HANDLE_ID.getAndIncrement();
        this.nativeTreePtr = nativeTreePtr;
        this.documentVersion = documentVersion;
        this.uri = Objects.requireNonNull(uri, "uri must not be null");
        this.languageId = Objects.requireNonNull(languageId, "languageId must not be null");
        this.snapshot = Objects.requireNonNull(snapshot, "snapshot must not be null");
        this.textLength = textLength;
        this.textHash = textHash;
        this.incremental = incremental;
        if (embeddedTrees == null || embeddedTrees.isEmpty()) {
            this.embeddedTrees = Collections.emptyList();
        } else {
            this.embeddedTrees = Collections.unmodifiableList(new ArrayList<>(embeddedTrees));
        }
        ACTIVE_HANDLE_COUNT.incrementAndGet();
    }

    public static int getActiveHandleCount() {
        return Math.max(0, ACTIVE_HANDLE_COUNT.get());
    }

    static void resetActiveHandleCountForTest() {
        ACTIVE_HANDLE_COUNT.set(0);
    }

    /**
     * Atomically acquires a lease if the handle has not already been retired.
     */
    @Nullable
    public CstLease acquire() {
        while (true) {
            int current = refCount.get();
            if (current <= 0) {
                return null;
            }
            if (refCount.compareAndSet(current, current + 1)) {
                return new CstLease(this);
            }
        }
    }

    /**
     * Releases one reference, destroying native host and embedded trees once refCount hits zero.
     */
    public void release() {
        int remaining = refCount.decrementAndGet();
        if (remaining == 0) {
            dispose();
        }
    }

    public int refCount() {
        return refCount.get();
    }

    public boolean isDisposed() {
        return disposed.get() || refCount.get() <= 0;
    }

    public long getHandleId() {
        return handleId;
    }

    public boolean isIncremental() {
        return incremental;
    }

    public long getNativeTreePtr() {
        return isDisposed() ? 0L : nativeTreePtr;
    }

    public long getDocumentVersion() {
        return documentVersion;
    }

    @NonNull
    public String getUri() {
        return uri;
    }

    @NonNull
    public String getLanguageId() {
        return languageId;
    }

    @NonNull
    public TextSnapshot getSnapshot() {
        return snapshot;
    }

    public int getTextLength() {
        return textLength;
    }

    public int getTextHash() {
        return textHash;
    }

    @NonNull
    public List<EmbeddedSubTree> getEmbeddedTrees() {
        return embeddedTrees;
    }

    public boolean matchesSnapshot(@NonNull TextSnapshot candidate) {
        if (isDisposed()) {
            return false;
        }
        String candidateLang = candidate.getLanguageId();
        if (!languageId.equalsIgnoreCase(candidateLang)) {
            return false;
        }
        if (candidate == snapshot) {
            return true;
        }
        String text = candidate.getText();
        if (text.length() != textLength || text.hashCode() != textHash) {
            return false;
        }
        // Version match is a fast stamp; identical content/hash shares the immutable CST even if
        // the highlighter (Content.getVersion()) and LSP facade (docVersion) advance separately.
        if (candidate.getVersion() == documentVersion) {
            return true;
        }
        return text.equals(snapshot.getText());
    }

    /**
     * Returns the lazily projected {@link JsSyntaxTree} derived once from this CST version.
     * Uses native flattening when Tree-sitter is loaded, falling back to {@link JsParser}
     * solely on headless JVM environments without the native shared library.
     */
    @Nullable
    public JsSyntaxTree getJsSyntaxTree() {
        if (isDisposed()) {
            return null;
        }
        ensureSemanticProjection();
        return projectedJsTree;
    }

    @Nullable
    public ScopeTree getScopeTree() {
        if (isDisposed()) {
            return null;
        }
        ensureSemanticProjection();
        return projectedScopeTree;
    }

    private void ensureSemanticProjection() {
        if (projectionAttempted) {
            return;
        }
        synchronized (projectionLock) {
            if (projectionAttempted || isDisposed()) {
                return;
            }
            boolean isJsLike = "javascript".equalsIgnoreCase(languageId)
                    || "typescript".equalsIgnoreCase(languageId)
                    || "js".equalsIgnoreCase(languageId)
                    || "ts".equalsIgnoreCase(languageId);

            JsSyntaxTree tree = null;
            if (isJsLike) {
                if (nativeTreePtr != 0L && NativeTreeSitterBridge.isAvailable()) {
                    try {
                        int cap = Math.max(256, Math.min(8192, textLength / 6 + 64));
                        JsSyntaxTree candidate = new JsSyntaxTree(cap);
                        NativeTreeSitterBridge.nativeFlattenToSyntaxTree(nativeTreePtr, candidate);
                        candidate.buildNodesByOffset();
                        if (candidate.nodeCount >= 1) {
                            tree = candidate;
                        }
                    } catch (Throwable ignored) {
                    }
                } else {
                    String text = snapshot.getText();
                    if (!text.isEmpty()) {
                        TokenStream tokens = JsLexer.tokenize(text);
                        tree = JsParser.parseFull(text, tokens);
                        if (tree != null) {
                            tree.buildNodesByOffset();
                        }
                    }
                }
            }
            this.projectedJsTree = tree;
            this.projectedScopeTree = (tree != null) ? ScopeTree.build(tree) : null;
            this.projectionAttempted = true;
        }
    }

    private void dispose() {
        if (!disposed.compareAndSet(false, true)) {
            return;
        }
        ACTIVE_HANDLE_COUNT.decrementAndGet();
        for (int i = 0; i < embeddedTrees.size(); i++) {
            embeddedTrees.get(i).dispose();
        }
        if (nativeTreePtr != 0L && NativeTreeSitterBridge.isAvailable()) {
            try {
                NativeTreeSitterBridge.nativeDeleteTree(nativeTreePtr);
            } catch (Throwable ignored) {
            }
        }
    }
}
