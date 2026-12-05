package com.cocode.vcode.ide.core.language;

import com.cocode.vcode.ide.core.language.treesitter.SemanticProjectionPort;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

/**
 * Encapsulates the output of a syntax parse pass.
 * Holds an optional projected semantic AST, the native Tree-sitter tree handle for
 * incremental re-parsing, and deterministic lifecycle cleanup hooks.
 */
public final class ParseResult implements AutoCloseable {

    private Object syntaxTree;
    private final long nativeTreeHandle;
    private final boolean isIncremental;
    private final Runnable closeHook;
    private boolean closed = false;

    public ParseResult(@Nullable Object syntaxTree,
                       long nativeTreeHandle,
                       boolean isIncremental,
                       @Nullable Runnable closeHook) {
        this.syntaxTree = syntaxTree;
        this.nativeTreeHandle = nativeTreeHandle;
        this.isIncremental = isIncremental;
        this.closeHook = closeHook;
    }

    public ParseResult(@NonNull Object syntaxTree) {
        this(syntaxTree, 0L, false, null);
    }

    @Nullable
    public synchronized Object getRawSyntaxTree() {
        if (syntaxTree == null && nativeTreeHandle != 0L && !closed) {
            syntaxTree = SemanticProjectionPort.Global.get().flattenNativeJsTree(nativeTreeHandle, 1024);
        }
        return syntaxTree;
    }

    @Nullable
    public <T> T getSyntaxTree(@NonNull Class<T> expectedType) {
        Object raw = getRawSyntaxTree();
        return expectedType.isInstance(raw) ? expectedType.cast(raw) : null;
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
