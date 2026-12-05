package com.cocode.vcode.ide.core.service;

import com.cocode.vcode.ide.core.platform.annotations.Nullable;

/**
 * Generic asynchronous callback interface for language intelligence service requests.
 * Results and error dispatches are guaranteed to arrive on the Android Main (UI) thread.
 *
 * @param <T> result payload type
 */
public interface Callback<T> {

    /**
     * Invoked upon successful completion of the asynchronous request.
     *
     * @param result returned payload (may be null when symbol or location is not found)
     */
    void onResult(@Nullable T result);

    /**
     * Invoked when the operation encounters a recoverable or unrecoverable error.
     * Default implementation is a safe no-op.
     *
     * @param errorMessage human-readable error explanation
     */
    default void onError(@Nullable String errorMessage) {
    }
}
