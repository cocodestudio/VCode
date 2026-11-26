package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Deterministic {@link AutoCloseable} read lease keeping a {@link CstHandle} alive while
 * highlighting, diagnostics, folding, symbols, or completion context resolution execute.
 */
public final class CstLease implements AutoCloseable {

    private final CstHandle handle;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    CstLease(@NonNull CstHandle handle) {
        this.handle = handle;
    }

    public long nativeTreePtr() {
        return closed.get() ? 0L : handle.getNativeTreePtr();
    }

    public long documentVersion() {
        return handle.getDocumentVersion();
    }

    @NonNull
    public String uri() {
        return handle.getUri();
    }

    @NonNull
    public String languageId() {
        return handle.getLanguageId();
    }

    @NonNull
    public TextSnapshot snapshot() {
        return handle.getSnapshot();
    }

    @NonNull
    public List<EmbeddedSubTree> embeddedTrees() {
        return handle.getEmbeddedTrees();
    }

    @Nullable
    public EmbeddedSubTree embeddedTreeAt(int offset) {
        List<EmbeddedSubTree> list = handle.getEmbeddedTrees();
        for (int i = 0; i < list.size(); i++) {
            EmbeddedSubTree sub = list.get(i);
            if (sub.containsOffset(offset)) {
                return sub;
            }
        }
        return null;
    }

    @Nullable
    public JsSyntaxTree getJsSyntaxTree() {
        return closed.get() ? null : handle.getJsSyntaxTree();
    }

    @Nullable
    public ScopeTree getScopeTree() {
        return closed.get() ? null : handle.getScopeTree();
    }

    public long handleId() {
        return handle.getHandleId();
    }

    public boolean isIncremental() {
        return handle.isIncremental();
    }

    public boolean isNative() {
        return !closed.get() && handle.getNativeTreePtr() != 0L;
    }

    public boolean isClosed() {
        return closed.get();
    }

    @NonNull
    CstHandle getHandle() {
        return handle;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            handle.release();
        }
    }
}
