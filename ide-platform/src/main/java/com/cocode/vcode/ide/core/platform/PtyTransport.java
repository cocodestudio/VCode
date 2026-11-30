package com.cocode.vcode.ide.core.platform;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

/**
 * Pure-Java transport abstraction decoupling terminal sessions from the Android JNI
 * {@code libvcode-pty.so} implementation module.
 */
public interface PtyTransport {

    boolean isNativeLoaded();

    @Nullable
    PtySessionProcess createSubprocess(@NonNull String[] cmd,
                                       @Nullable String cwd,
                                       @Nullable String[] env,
                                       int rows,
                                       int cols);

    void reapDeadProcesses();

    PtyTransport NO_OP = new PtyTransport() {
        @Override
        public boolean isNativeLoaded() {
            return false;
        }

        @Nullable
        @Override
        public PtySessionProcess createSubprocess(@NonNull String[] cmd,
                                                  @Nullable String cwd,
                                                  @Nullable String[] env,
                                                  int rows,
                                                  int cols) {
            return null;
        }

        @Override
        public void reapDeadProcesses() {
        }
    };

    /**
     * Process-wide registry populated by the native PTY backend at startup.
     */
    final class Global {
        private static volatile PtyTransport instance = NO_OP;

        private Global() {
        }

        public static void set(@Nullable PtyTransport transport) {
            instance = transport != null ? transport : NO_OP;
        }

        @NonNull
        public static PtyTransport get() {
            return instance;
        }
    }
}
