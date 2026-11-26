package com.cocode.vcode.ide.core.language;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;

/**
 * Encapsulates the output of a syntax parse pass.
 * Holds the in-memory {@link JsSyntaxTree} for downstream analysis (scoping, linting, completion),
 * the native tree pointer for incremental re-parsing, and lifecycle cleanup hooks.
 */
public final class ParseResult implements AutoCloseable {

    private JsSyntaxTree syntaxTree;
    private final long nativeTreeHandle;
    private final boolean isIncremental;
    private final Runnable closeHook;
    private boolean closed = false;

    public ParseResult(@Nullable JsSyntaxTree syntaxTree,
                       long nativeTreeHandle,
                       boolean isIncremental,
                       @Nullable Runnable closeHook) {
        this.syntaxTree = syntaxTree;
        this.nativeTreeHandle = nativeTreeHandle;
        this.isIncremental = isIncremental;
        this.closeHook = closeHook;
    }

    public ParseResult(@NonNull JsSyntaxTree syntaxTree) {
        this(syntaxTree, 0L, false, null);
    }

    @Nullable
    public synchronized JsSyntaxTree getSyntaxTree() {
        if (syntaxTree == null && nativeTreeHandle != 0L && !closed) {
            JsSyntaxTree st = new JsSyntaxTree(1024);
            try {
                NativeTreeSitterBridge.nativeFlattenToSyntaxTree(nativeTreeHandle, st);
                st.buildNodesByOffset();
                this.syntaxTree = st;
            } catch (Throwable ignored) {
            }
        }
        return syntaxTree;
    }

    public synchronized long getNativeTreeHandle() {
        return closed ? 0L : nativeTreeHandle;
    }

    public boolean isIncremental() {
        return isIncremental;
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            if (closeHook != null) {
                try {
                    closeHook.run();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
