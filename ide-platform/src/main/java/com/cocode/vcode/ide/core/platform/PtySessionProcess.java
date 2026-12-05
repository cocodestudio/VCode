package com.cocode.vcode.ide.core.platform;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.io.InputStream;
import java.io.OutputStream;

/**
 * Pure-Java contract for a subprocess attached to a native PTY master file descriptor.
 */
public interface PtySessionProcess {

    int getPid();

    @NonNull
    InputStream getInputStream();

    @NonNull
    OutputStream getOutputStream();

    void setWindowSize(int rows, int cols);

    void sendSignal(int signal);

    int waitFor();

    void destroy();
}
