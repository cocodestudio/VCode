package com.cocode.vcode.ide.core.lsp;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Lightweight cooperative cancellation token for background analysis, AST parsing,
 * linters, and completions.
 * <p>
 * Keystrokes or editor state changes can cancel the token instantly, allowing running
 * worker threads to abort work early before consuming CPU cycles or memory.
 */
public final class CancellationToken {

    private volatile boolean cancelled = false;
    private final List<Runnable> cancelListeners = new CopyOnWriteArrayList<>();

    /**
     * Registers a callback invoked immediately when cancellation is triggered.
     * If the token is already cancelled, runs the callback synchronously.
     */
    public void onCancelled(@NonNull Runnable action) {
        if (cancelled) {
            action.run();
        } else {
            cancelListeners.add(action);
        }
    }

    /**
     * Removes a previously registered cancellation listener.
     *
     * @param action the listener to remove
     */
    public void removeListener(@NonNull Runnable action) {
        cancelListeners.remove(action);
    }

    /**
     * Marks this token as cancelled and notifies all registered listeners.
     */
    public void cancel() {
        this.cancelled = true;
        for (Runnable listener : cancelListeners) {
            try {
                listener.run();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Checks if cancellation has been requested.
     *
     * @return true if cancelled, false otherwise
     */
    public boolean isCancelled() {
        return cancelled;
    }

    /**
     * Throws an {@link OperationCancelledException} if cancellation has been requested.
     */
    public void throwIfCancelled() throws OperationCancelledException {
        if (cancelled) {
            throw new OperationCancelledException();
        }
    }
}
