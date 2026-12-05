package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Concrete {@link CstLease} backed by a reference-counted {@link CstHandle}.
 */
public final class HandleCstLease implements CstLease {

    private final CstHandle handle;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    HandleCstLease(@NonNull CstHandle handle) {
        this.handle = handle;
    }

    @Override
    public long nativeTreePtr() {
        return closed.get() ? 0L : handle.getNativeTreePtr();
    }

    @Override
    public long documentVersion() {
        return handle.getDocumentVersion();
    }

    @NonNull
    @Override
    public String uri() {
        return handle.getUri();
    }

    @NonNull
    @Override
    public String languageId() {
        return handle.getLanguageId();
    }

    @NonNull
    @Override
    public TextSnapshot snapshot() {
        return handle.getSnapshot();
    }

    @NonNull
    @Override
    public List<EmbeddedSubTree> embeddedTrees() {
        return handle.getEmbeddedTrees();
    }

    @Nullable
    @Override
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
    @Override
    public Object getSyntaxTreeAttachment() {
        return closed.get() ? null : handle.getSyntaxTreeAttachment();
    }

    @Nullable
    @Override
    public Object getScopeTreeAttachment() {
        return closed.get() ? null : handle.getScopeTreeAttachment();
    }

    @Override
    public long handleId() {
        return handle.getHandleId();
    }

    @Override
    public boolean isIncremental() {
        return handle.isIncremental();
    }

    @Override
    public boolean isNative() {
        return !closed.get() && handle.getNativeTreePtr() != 0L;
    }

    @Override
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
