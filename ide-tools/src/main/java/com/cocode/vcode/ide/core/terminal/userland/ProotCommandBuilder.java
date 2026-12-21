package com.cocode.vcode.ide.core.terminal.userland;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Constructs PRoot container invocation arguments and runtime environment maps,
 * isolating Android 10+ W^X loader binary lookup from {@link UserlandBootstrapManager}.
 */
final class ProotCommandBuilder {

    @NonNull
    File getProotBinary(@NonNull UserlandEnvironment env) {
        return new File(env.getNativeLibraryDir(), "libproot.so");
    }

    @NonNull
    File getProotLoader(@NonNull UserlandEnvironment env) {
        return new File(env.getNativeLibraryDir(), "libloader.so");
    }

    @Nullable
    File getProotLoader32(@NonNull UserlandEnvironment env, @NonNull SelinuxExecutionGate gate) {
        String nativeLibDir = env.getNativeLibraryDir();
        if (nativeLibDir != null) {
            File dedicated32 = new File(nativeLibDir, "libloader32.so");
            if (gate.isValidElfExecutable(dedicated32)
                    && gate.readElfClass(dedicated32) == UserlandBootstrapManager.ELF_CLASS_32) {
                return dedicated32;
            }
        }
        File primaryLoader = getProotLoader(env);
        if (gate.isValidElfExecutable(primaryLoader)
                && gate.readElfClass(primaryLoader) == UserlandBootstrapManager.ELF_CLASS_32) {
            return primaryLoader;
        }
        return null;
    }

    boolean isProotAvailable(@NonNull UserlandEnvironment env, @NonNull SelinuxExecutionGate gate) {
        File proot = getProotBinary(env);
        if (!gate.isValidElfExecutable(proot) || !gate.isWithinAppExecutionBoundary(env, proot)) {
            return false;
        }
        if (env.getSdkInt() >= 29) {
            File loader = getProotLoader(env);
            return gate.isValidElfExecutable(loader) && gate.isWithinAppExecutionBoundary(env, loader);
        }
        return true;
    }

    @NonNull
    List<String> buildProotCommand(@NonNull File prootBin,
                                   @NonNull String prefixPath,
                                   @Nullable File projectRoot,
                                   @NonNull File homeDir,
                                   @Nullable String workingDirInGuest,
                                   @NonNull List<String> guestCommand,
                                   @NonNull SelinuxExecutionGate gate) {
        List<String> prootCmd = new ArrayList<>();
        prootCmd.add(prootBin.getAbsolutePath());
        prootCmd.add("--link2symlink");
        prootCmd.add("-r");
        prootCmd.add(prefixPath);
        prootCmd.add("-0");
        prootCmd.add("-w");
        prootCmd.add(workingDirInGuest != null && !workingDirInGuest.isEmpty() ? workingDirInGuest : "/workspace");
        prootCmd.add("-b");
        prootCmd.add("/dev");
        prootCmd.add("-b");
        prootCmd.add("/dev/pts");
        prootCmd.add("-b");
        prootCmd.add("/proc");
        prootCmd.add("-b");
        prootCmd.add("/sys");
        if (new File("/system").exists()) {
            prootCmd.add("-b");
            prootCmd.add("/system");
        }
        if (new File("/apex").exists()) {
            prootCmd.add("-b");
            prootCmd.add("/apex");
        }
        if (new File("/vendor").exists()) {
            prootCmd.add("-b");
            prootCmd.add("/vendor");
        }
        if (new File("/linkerconfig").exists()) {
            File guestLinkerConfig = new File(prefixPath, "linkerconfig");
            if (!guestLinkerConfig.exists()) {
                guestLinkerConfig.mkdirs();
            }
            prootCmd.add("-b");
            prootCmd.add("/linkerconfig");
        }
        if (projectRoot != null) {
            prootCmd.add("-b");
            prootCmd.add(projectRoot.getAbsolutePath() + ":/workspace");
        }
        prootCmd.add("-b");
        prootCmd.add(homeDir.getAbsolutePath() + ":/root");
        if (new File("/storage").exists()) {
            File guestStorage = new File(prefixPath, "storage");
            if (!guestStorage.exists()) {
                guestStorage.mkdirs();
            }
            prootCmd.add("-b");
            prootCmd.add("/storage");
        }
        if (new File("/sdcard").exists()) {
            File guestSdcard = new File(prefixPath, "sdcard");
            if (!guestSdcard.exists()) {
                guestSdcard.mkdirs();
            }
            prootCmd.add("-b");
            prootCmd.add("/sdcard");
        }

        if (!guestCommand.isEmpty()) {
            prootCmd.addAll(guestCommand);
        } else {
            File prefixDir = new File(prefixPath);
            File containerSh = new File(prefixDir, "bin/sh");
            File containerBash = new File(prefixDir, "bin/bash");
            File bashResolved = gate.resolveGuestFile(prefixDir, containerBash);
            boolean bashIsBusybox = bashResolved != null && "busybox".equals(bashResolved.getName());
            if (!bashIsBusybox && gate.isElfBinaryInPrefix(prefixDir, containerBash)) {
                prootCmd.add("/bin/bash");
            } else {
                prootCmd.add("/bin/sh");
            }
            prootCmd.add("-l");
        }
        return prootCmd;
    }

    @NonNull
    Map<String, String> prepareProotEnvironment(@NonNull UserlandEnvironment env,
                                                @NonNull SelinuxExecutionGate gate,
                                                @Nullable Map<String, String> baseEnv,
                                                @Nullable String projectName) {
        Map<String, String> prootEnv = baseEnv != null ? new HashMap<>(baseEnv) : new HashMap<>();

        File prootLoader = getProotLoader(env);
        if (prootLoader.exists()) {
            prootEnv.put("PROOT_LOADER", prootLoader.getAbsolutePath());
        }
        File prootLoader32 = getProotLoader32(env, gate);
        if (prootLoader32 != null) {
            prootEnv.put("PROOT_LOADER_32", prootLoader32.getAbsolutePath());
        } else {
            prootEnv.remove("PROOT_LOADER_32");
        }

        File tmpDir = env.getTmpDir();
        if (!tmpDir.exists() && !tmpDir.mkdirs()) {
            tmpDir = new File(env.getCacheDir(), "tmp");
            tmpDir.mkdirs();
        }
        tmpDir.setReadable(true, false);
        tmpDir.setWritable(true, false);
        tmpDir.setExecutable(true, false);
        String tmpPath;
        try {
            tmpPath = tmpDir.getCanonicalPath();
        } catch (Exception e) {
            tmpPath = tmpDir.getAbsolutePath();
        }
        prootEnv.put("PROOT_TMP_DIR", tmpPath);
        prootEnv.put("TMPDIR", tmpPath);
        prootEnv.put("PROOT_IGNORE_MISSING_BINDINGS", "1");

        String nativeLibDir = env.getNativeLibraryDir();
        String systemLibDir = new File("/system/lib64").exists() ? "/system/lib64" : "/system/lib";
        prootEnv.put("LD_LIBRARY_PATH", (nativeLibDir != null ? nativeLibDir + ":" : "") + systemLibDir);
        prootEnv.put("TERM", "xterm-256color");
        prootEnv.put("LANG", "C.UTF-8");
        prootEnv.put("HOME", "/workspace");
        prootEnv.put("HISTFILE", "/root/.vcode_history");
        prootEnv.put("HISTSIZE", "1000");
        prootEnv.put("HISTFILESIZE", "1000");
        prootEnv.put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/system/bin");
        String resolvedProjectName = (projectName != null && !projectName.trim().isEmpty())
                ? projectName.trim() : "vcode";
        prootEnv.put("VCODE_PROJECT_NAME", resolvedProjectName);
        prootEnv.put("PYTHONUNBUFFERED", "1");
        prootEnv.put("PS1", resolvedProjectName + ":~$ ");
        prootEnv.put("ENV", "/etc/profile.d/vcode.sh");
        prootEnv.put("XDG_CACHE_HOME", "/root/.cache");
        prootEnv.put("XDG_CONFIG_HOME", "/root/.config");
        prootEnv.put("XDG_DATA_HOME", "/root/.local/share");
        prootEnv.put("NPM_CONFIG_CACHE", "/root/.npm");
        prootEnv.put("PIP_CACHE_DIR", "/root/.cache/pip");
        prootEnv.remove("LD_PRELOAD");
        return prootEnv;
    }

    @NonNull
    Map<String, String> buildExecutionEnvironment(@NonNull UserlandEnvironment env,
                                                  @Nullable Map<String, String> baseEnv) {
        return buildExecutionEnvironment(env, baseEnv, null);
    }

    @NonNull
    Map<String, String> buildExecutionEnvironment(@NonNull UserlandEnvironment env,
                                                  @Nullable Map<String, String> baseEnv,
                                                  @Nullable List<String> command) {
        Map<String, String> out = baseEnv != null ? new HashMap<>(baseEnv) : new HashMap<>();
        File prefixDir = env.getPrefixDir();
        out.put("PREFIX", prefixDir.getAbsolutePath());
        out.remove("LD_PRELOAD");

        if (isPlainSystemShellCommand(command)) {
            // Avoid polluting /system/bin/sh and system utilities with app native or userland libs.
            out.remove("LD_LIBRARY_PATH");
            return out;
        }

        String nativeLibDir = env.getNativeLibraryDir();
        String systemLibDir = new File("/system/lib64").exists() ? "/system/lib64" : "/system/lib";
        StringBuilder ldLibraryPath = new StringBuilder();
        if (nativeLibDir != null && !nativeLibDir.isEmpty()) {
            ldLibraryPath.append(nativeLibDir);
        }
        String prefixLib = new File(prefixDir, "lib").getAbsolutePath();
        for (String p : new String[]{prefixLib, systemLibDir}) {
            if (ldLibraryPath.length() > 0) ldLibraryPath.append(':');
            ldLibraryPath.append(p);
        }
        out.put("LD_LIBRARY_PATH", ldLibraryPath.toString());
        return out;
    }

    private static boolean isPlainSystemShellCommand(@Nullable List<String> command) {
        if (command == null || command.isEmpty()) {
            return false;
        }
        String argv0 = command.get(0);
        if (argv0 == null) {
            return false;
        }
        return "/system/bin/sh".equals(argv0)
                || "/bin/sh".equals(argv0)
                || "sh".equals(argv0)
                || "cmd.exe".equals(argv0);
    }
}
