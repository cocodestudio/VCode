package com.cocode.vcode.ide.core.platform;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * Pure-Java logging port decoupling core, data, git, and utils from {@code android.util.Log}.
 */
public interface IdeLogger {

    IdeLogger NO_OP = new IdeLogger() {
        @Override
        public void d(@NonNull String tag, @NonNull String message) {
        }

        @Override
        public void i(@NonNull String tag, @NonNull String message) {
        }

        @Override
        public void w(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
        }

        @Override
        public void e(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
        }
    };

    IdeLogger SYSTEM = new IdeLogger() {
        @Override
        public void d(@NonNull String tag, @NonNull String message) {
        }

        @Override
        public void i(@NonNull String tag, @NonNull String message) {
        }

        @Override
        public void w(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
            System.err.println("W/" + tag + ": " + message + formatThrowable(throwable));
        }

        @Override
        public void e(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
            System.err.println("E/" + tag + ": " + message + formatThrowable(throwable));
        }

        private String formatThrowable(@Nullable Throwable t) {
            if (t == null) {
                return "";
            }
            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            t.printStackTrace(pw);
            return "\n" + sw;
        }
    };

    void d(@NonNull String tag, @NonNull String message);

    void i(@NonNull String tag, @NonNull String message);

    default void w(@NonNull String tag, @NonNull String message) {
        w(tag, message, null);
    }

    void w(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable);

    default void e(@NonNull String tag, @NonNull String message) {
        e(tag, message, null);
    }

    void e(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable);

    /**
     * Process-wide fallback logger used by static helpers that cannot take a constructor-injected logger.
     */
    final class Global {
        private static volatile IdeLogger current = SYSTEM;

        private Global() {
        }

        @NonNull
        public static IdeLogger get() {
            return current;
        }

        public static void set(@Nullable IdeLogger logger) {
            current = logger != null ? logger : SYSTEM;
        }

        public static void d(@NonNull String tag, @NonNull String message) {
            current.d(tag, message);
        }

        public static void i(@NonNull String tag, @NonNull String message) {
            current.i(tag, message);
        }

        public static void w(@NonNull String tag, @NonNull String message) {
            current.w(tag, message, null);
        }

        public static void w(@NonNull String tag, @NonNull String message, @Nullable Throwable t) {
            current.w(tag, message, t);
        }

        public static void e(@NonNull String tag, @NonNull String message) {
            current.e(tag, message, null);
        }

        public static void e(@NonNull String tag, @NonNull String message, @Nullable Throwable t) {
            current.e(tag, message, t);
        }
    }
}
