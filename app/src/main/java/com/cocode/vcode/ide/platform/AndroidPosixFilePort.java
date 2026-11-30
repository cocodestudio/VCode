package com.cocode.vcode.ide.platform;

import android.system.Os;

import com.cocode.vcode.ide.core.platform.PosixFilePort;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.io.File;

/**
 * Android {@link Os} implementation of {@link PosixFilePort} preserving symlink creation and
 * executable permissions inside private app storage.
 */
public final class AndroidPosixFilePort implements PosixFilePort {

    @Override
    public boolean remove(@NonNull File file) {
        try {
            Os.remove(file.getAbsolutePath());
            return true;
        } catch (Throwable ignored) {
            return PosixFilePort.DEFAULT.remove(file);
        }
    }

    @Override
    public boolean symlink(@NonNull String target, @NonNull File linkFile) {
        try {
            Os.symlink(target, linkFile.getAbsolutePath());
            return linkFile.exists() || java.nio.file.Files.isSymbolicLink(linkFile.toPath());
        } catch (Throwable ignored) {
            return PosixFilePort.DEFAULT.symlink(target, linkFile);
        }
    }

    @Override
    public boolean chmodExecutable(@NonNull File file) {
        try {
            Os.chmod(file.getAbsolutePath(), 0755);
            return true;
        } catch (Throwable ignored) {
            return PosixFilePort.DEFAULT.chmodExecutable(file);
        }
    }
}
