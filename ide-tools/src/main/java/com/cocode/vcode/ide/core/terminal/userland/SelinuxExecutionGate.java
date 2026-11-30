package com.cocode.vcode.ide.core.terminal.userland;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Enforces Android 10+ SELinux W^X execution boundaries, ELF/interpreter inspection,
 * permission-stamp gating, guest symlink resolution, and safe execution routing.
 */
final class SelinuxExecutionGate {

    private static final int ELF_TYPE_EXEC = 2;
    private static final int ELF_TYPE_DYN = 3;
    private static final int PT_INTERP = 3;
    private static final int MAX_SYMLINK_DEPTH = 16;
    private static final int MAX_EXEC_ROUTING_DEPTH = 4;

    boolean hasPermissionsStamp(@NonNull File prefixDir) {
        return new File(prefixDir, UserlandBootstrapManager.PERMS_STAMP_FILE).exists();
    }

    void markPermissionsOk(@NonNull File prefixDir) {
        if (!prefixDir.exists()) return;
        try {
            new File(prefixDir, UserlandBootstrapManager.PERMS_STAMP_FILE).createNewFile();
        } catch (IOException ignored) {
        }
    }

    boolean invalidatePermissionsStamp(@NonNull File prefixDir) {
        if (!prefixDir.exists()) return false;
        File stamp = new File(prefixDir, UserlandBootstrapManager.PERMS_STAMP_FILE);
        return stamp.exists() && stamp.delete();
    }

    void ensureTargetExecutable(@NonNull File prefixDir, @Nullable File target) {
        if (target == null || !target.exists()) return;
        if (!target.canExecute()) {
            UserlandTarExtractor.setExecutable(target);
        }
        File resolved = resolveGuestFile(prefixDir, target);
        if (resolved != null && !resolved.equals(target) && resolved.exists() && !resolved.canExecute()) {
            UserlandTarExtractor.setExecutable(resolved);
        }
    }

    void ensureExecutablePermissions(@NonNull UserlandEnvironment env) {
        File prefixDir = env.getPrefixDir();
        if (!hasPermissionsStamp(prefixDir)) {
            ensureExecutablePermissions(prefixDir);
        }
    }

    void ensureExecutablePermissions(@NonNull File prefixDir) {
        if (!prefixDir.exists() || !prefixDir.isDirectory()) return;
        String[] execDirs = {
                "bin", "sbin", "libexec",
                "usr/bin", "usr/sbin", "usr/libexec",
                "usr/local/bin", "usr/local/sbin"
        };
        for (String rel : execDirs) {
            chmodDirectoryExecutables(prefixDir, new File(prefixDir, rel), false, 0);
        }
        String[] libDirs = {"lib", "lib64", "usr/lib", "usr/lib64"};
        for (String rel : libDirs) {
            chmodDirectoryExecutables(prefixDir, new File(prefixDir, rel), true, 0);
        }
        markPermissionsOk(prefixDir);
    }

    private void chmodDirectoryExecutables(@NonNull File prefixDir,
                                           @Nullable File dir,
                                           boolean sharedLibsOnly,
                                           int depth) {
        if (dir == null || !dir.isDirectory() || depth > 3) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            try {
                if (Files.isSymbolicLink(child.toPath())) {
                    File resolved = resolveGuestFile(prefixDir, child);
                    if (resolved != null && resolved.isFile() && isPathWithinDirectory(resolved, prefixDir)) {
                        if (!sharedLibsOnly || isSharedLibOrElf(resolved)) {
                            UserlandTarExtractor.setExecutable(resolved);
                        }
                    }
                    continue;
                }
            } catch (Throwable ignored) {
            }
            if (child.isDirectory()) {
                chmodDirectoryExecutables(prefixDir, child, sharedLibsOnly, depth + 1);
            } else if (child.isFile()) {
                if (!sharedLibsOnly || isSharedLibOrElf(child)) {
                    UserlandTarExtractor.setExecutable(child);
                }
            }
        }
    }

    private boolean isSharedLibOrElf(@NonNull File file) {
        String name = file.getName();
        return name.endsWith(".so") || name.contains(".so.") || isValidElfExecutable(file);
    }

    boolean isBashAvailable(@NonNull UserlandEnvironment env,
                            @NonNull ProotCommandBuilder prootBuilder) {
        if (getPackagedBinary(env, "bash") != null) return true;
        File prefixDir = env.getPrefixDir();
        File bash = env.getBashFile();
        if (!isElfBinaryInPrefix(prefixDir, bash)) return false;
        File resolved = resolveGuestFile(prefixDir, bash);
        if (resolved == null) return false;
        if (env.getSdkInt() < 29) return resolved.canExecute();
        if (prootBuilder.isProotAvailable(env, this)) return true;
        return canExecuteViaSystemLinker(resolved)
                && resolveSystemDynamicLinkerPath(readElfClass(resolved), readElfInterpreter(resolved)) != null;
    }

    boolean isElfBinary(@Nullable File file) {
        if (file == null || !file.isFile() || file.length() < 4) return false;
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] header = new byte[4];
            return fis.read(header) == 4
                    && header[0] == 0x7f && header[1] == 'E' && header[2] == 'L' && header[3] == 'F';
        } catch (Exception ignored) {
            return false;
        }
    }

    boolean isValidHostShellTarget(@NonNull File candidate) {
        try {
            File canonical = candidate.getCanonicalFile();
            String canonPath = canonical.getAbsolutePath();
            if (canonPath.startsWith("/system/") || canonPath.startsWith("/apex/") || canonPath.startsWith("/vendor/")) {
                return candidate.getName().equals(canonical.getName());
            }
        } catch (IOException ignored) {
        }
        return true;
    }

    boolean isValidElfExecutable(@Nullable File file) {
        if (file == null || !file.isFile() || file.length() < 52) return false;
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] ehdr = new byte[64];
            int read = fis.read(ehdr);
            if (read < 20) return false;
            if (ehdr[0] != 0x7f || ehdr[1] != 'E' || ehdr[2] != 'L' || ehdr[3] != 'F') return false;
            int elfClass = ehdr[4] & 0xFF;
            int elfData = ehdr[5] & 0xFF;
            if ((elfClass != UserlandBootstrapManager.ELF_CLASS_32
                    && elfClass != UserlandBootstrapManager.ELF_CLASS_64)
                    || (elfData != 1 && elfData != 2)) {
                return false;
            }
            if (elfClass == UserlandBootstrapManager.ELF_CLASS_64 && read < 64) return false;
            int eType = readUInt16(ehdr, 16, elfData == 1);
            return eType == ELF_TYPE_EXEC || eType == ELF_TYPE_DYN;
        } catch (Exception ignored) {
            return false;
        }
    }

    int readElfClass(@Nullable File file) {
        if (file == null || !file.isFile() || file.length() < 16) {
            return UserlandBootstrapManager.ELF_CLASS_NONE;
        }
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] ident = new byte[16];
            if (fis.read(ident) < 6) return UserlandBootstrapManager.ELF_CLASS_NONE;
            if (ident[0] != 0x7f || ident[1] != 'E' || ident[2] != 'L' || ident[3] != 'F') {
                return UserlandBootstrapManager.ELF_CLASS_NONE;
            }
            int cls = ident[4] & 0xFF;
            return (cls == UserlandBootstrapManager.ELF_CLASS_32
                    || cls == UserlandBootstrapManager.ELF_CLASS_64)
                    ? cls : UserlandBootstrapManager.ELF_CLASS_NONE;
        } catch (Exception ignored) {
            return UserlandBootstrapManager.ELF_CLASS_NONE;
        }
    }

    @Nullable
    String readElfInterpreter(@Nullable File file) {
        if (!isValidElfExecutable(file)) return null;
        long fileLen = file.length();
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            byte[] ehdr = new byte[64];
            if (raf.read(ehdr) < 52) return null;
            int elfClass = ehdr[4] & 0xFF;
            boolean littleEndian = (ehdr[5] & 0xFF) == 1;

            long phOff;
            int phEntSize;
            int phNum;
            if (elfClass == UserlandBootstrapManager.ELF_CLASS_64) {
                phOff = readUInt64(ehdr, 32, littleEndian);
                phEntSize = readUInt16(ehdr, 54, littleEndian);
                phNum = readUInt16(ehdr, 56, littleEndian);
                if (phEntSize < 56) return null;
            } else if (elfClass == UserlandBootstrapManager.ELF_CLASS_32) {
                phOff = readUInt32(ehdr, 28, littleEndian);
                phEntSize = readUInt16(ehdr, 42, littleEndian);
                phNum = readUInt16(ehdr, 44, littleEndian);
                if (phEntSize < 32) return null;
            } else {
                return null;
            }
            if (phOff <= 0 || phOff >= fileLen || phNum <= 0) return null;

            int cappedCount = Math.min(phNum, 64);
            byte[] phdr = new byte[Math.min(phEntSize, 128)];
            for (int i = 0; i < cappedCount; i++) {
                long offset = phOff + ((long) i * phEntSize);
                if (offset + phdr.length > fileLen) break;
                raf.seek(offset);
                raf.readFully(phdr, 0, Math.min(phEntSize, phdr.length));
                if (readUInt32(phdr, 0, littleEndian) == PT_INTERP) {
                    long pOffset = (elfClass == UserlandBootstrapManager.ELF_CLASS_64)
                            ? readUInt64(phdr, 8, littleEndian)
                            : readUInt32(phdr, 4, littleEndian);
                    long pFilesz = (elfClass == UserlandBootstrapManager.ELF_CLASS_64)
                            ? readUInt64(phdr, 32, littleEndian)
                            : readUInt32(phdr, 16, littleEndian);
                    if (pFilesz <= 0 || pFilesz > 4096 || pOffset < 0 || pOffset + pFilesz > fileLen) {
                        return null;
                    }
                    byte[] interpBytes = new byte[(int) pFilesz];
                    raf.seek(pOffset);
                    raf.readFully(interpBytes);
                    int len = interpBytes.length;
                    while (len > 0 && interpBytes[len - 1] == 0) len--;
                    return new String(interpBytes, 0, len, StandardCharsets.UTF_8).trim();
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    boolean canExecuteViaSystemLinker(@Nullable File elfFile) {
        if (!isValidElfExecutable(elfFile)) return false;
        int eType = readElfType(elfFile);
        String interp = readElfInterpreter(elfFile);
        if (interp != null) {
            return interp.startsWith("/system/bin/linker") || interp.startsWith("/apex/");
        }
        return eType == ELF_TYPE_DYN;
    }

    private int readElfType(@NonNull File file) {
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] buf = new byte[20];
            if (fis.read(buf) < 18) return 0;
            return readUInt16(buf, 16, (buf[5] & 0xFF) == 1);
        } catch (Exception ignored) {
            return 0;
        }
    }

    @Nullable
    String resolveSystemDynamicLinkerPath(int elfClass, @Nullable String elfInterpreter) {
        if (elfClass != UserlandBootstrapManager.ELF_CLASS_32
                && elfClass != UserlandBootstrapManager.ELF_CLASS_64) {
            return null;
        }
        if (elfInterpreter != null
                && (elfInterpreter.startsWith("/system/bin/linker") || elfInterpreter.startsWith("/apex/"))
                && new File(elfInterpreter).exists()) {
            return elfInterpreter;
        }
        String[] candidates = (elfClass == UserlandBootstrapManager.ELF_CLASS_64)
                ? new String[]{
                        "/system/bin/linker64",
                        "/apex/com.android.runtime/bin/linker64",
                        "/apex/com.android.art/bin/linker64"
                }
                : new String[]{
                        "/system/bin/linker",
                        "/apex/com.android.runtime/bin/linker",
                        "/apex/com.android.art/bin/linker"
                };
        for (String candidate : candidates) {
            if (new File(candidate).exists()) return candidate;
        }
        if (new File("/system/bin").isDirectory()) return null;
        if (elfInterpreter != null
                && (elfInterpreter.startsWith("/system/bin/linker") || elfInterpreter.startsWith("/apex/"))) {
            return elfInterpreter;
        }
        return elfClass == UserlandBootstrapManager.ELF_CLASS_64 ? "/system/bin/linker64" : "/system/bin/linker";
    }

    @Nullable
    File resolveGuestFile(@NonNull File prefixDir, @NonNull File guestFile) {
        File current = guestFile;
        for (int hop = 0; hop < MAX_SYMLINK_DEPTH; hop++) {
            String linkTarget = readSymlinkOrFallbackTarget(current);
            if (linkTarget == null || linkTarget.isEmpty()) {
                return current.exists() ? current : null;
            }
            if (linkTarget.startsWith("/")) {
                if (isHostSystemPath(linkTarget)) {
                    current = new File(linkTarget);
                    continue;
                }
                File mapped = mapGuestPathToHost(prefixDir, linkTarget);
                if (mapped == null) return null;
                current = mapped;
            } else {
                File parent = current.getParentFile();
                current = (parent != null) ? new File(parent, linkTarget) : new File(prefixDir, linkTarget);
            }
        }
        return null;
    }

    boolean isElfBinaryInPrefix(@NonNull File prefixDir, @Nullable File file) {
        if (file == null) return false;
        File resolved = resolveGuestFile(prefixDir, file);
        return isValidElfExecutable(resolved) || isElfBinary(resolved);
    }

    boolean isWithinAppExecutionBoundary(@NonNull UserlandEnvironment env, @Nullable File executable) {
        if (executable == null) return false;
        String execPath = normalizeCanonicalPath(executable);
        if (execPath == null) return false;

        String rawNativeLibDir = env.getNativeLibraryDir();
        String nativeLibDir = (rawNativeLibDir != null && !rawNativeLibDir.isEmpty())
                ? normalizeCanonicalPath(new File(rawNativeLibDir))
                : null;
        if (nativeLibDir != null && isNormalizedPathUnder(execPath, nativeLibDir)) return true;

        String filesPath = normalizeCanonicalPath(env.getFilesDir());
        if (filesPath != null && isNormalizedPathUnder(execPath, filesPath)) return false;

        String cachePath = normalizeCanonicalPath(env.getCacheDir());
        if (cachePath != null && isNormalizedPathUnder(execPath, cachePath)) return false;

        if (isAllowedSystemBinaryPath(execPath)) return true;

        if (File.separatorChar == '\\' && !new File("/system/bin").isDirectory()) {
            String rawPosix = executable.getPath().replace('\\', '/');
            return !rawPosix.contains("..") && isAllowedSystemBinaryPath(rawPosix);
        }
        return false;
    }

    boolean isExecutionTargetAllowed(@NonNull UserlandEnvironment env, @Nullable List<String> command) {
        if (command == null || command.isEmpty()) return false;
        String argv0 = command.get(0);
        if (argv0 == null || argv0.trim().isEmpty()) return false;
        File target = new File(argv0);
        if (env.getSdkInt() >= 29) {
            return isWithinAppExecutionBoundary(env, target);
        }
        return target.exists() && (isWithinAppExecutionBoundary(env, target)
                || isValidElfExecutable(target)
                || startsWithShebang(target));
    }

    @Nullable
    File getPackagedBinary(@NonNull UserlandEnvironment env, @NonNull String binaryName) {
        String nativeLibDir = env.getNativeLibraryDir();
        if (nativeLibDir == null || nativeLibDir.isEmpty()) return null;
        String cleanName = new File(binaryName.trim()).getName();
        if (cleanName.isEmpty() || cleanName.contains("..")) return null;

        List<String> candidates = new ArrayList<>();
        switch (cleanName) {
            case "sh": candidates.add("libsh.so"); break;
            case "bash": candidates.add("libbash.so"); break;
            case "python3":
            case "python":
                candidates.add("libpython3.so");
                candidates.add("libpython.so");
                break;
            case "node":
            case "nodejs":
                candidates.add("libnode.so");
                candidates.add("libnodejs.so");
                break;
            case "proot": candidates.add("libproot.so"); break;
            default:
                candidates.add(cleanName.startsWith("lib") && cleanName.endsWith(".so")
                        ? cleanName : ("lib" + cleanName + ".so"));
                break;
        }
        File libDir = new File(nativeLibDir);
        for (String soName : candidates) {
            File candidate = new File(libDir, soName);
            if (isValidElfExecutable(candidate)) {
                UserlandTarExtractor.setExecutable(candidate);
                return candidate;
            }
        }
        return null;
    }

    @Nullable
    File resolveUserlandBinary(@NonNull UserlandEnvironment env, @NonNull String binaryNameOrPath) {
        String trimmed = binaryNameOrPath.trim();
        if (trimmed.isEmpty()) return null;
        File prefixDir = env.getPrefixDir();
        if (trimmed.startsWith("/")) {
            File raw = new File(trimmed);
            if (isPathWithinDirectory(raw, prefixDir) && raw.exists()) {
                return resolveGuestFile(prefixDir, raw);
            }
            return mapGuestPathToHost(prefixDir, trimmed);
        }

        List<String> names = new ArrayList<>();
        names.add(trimmed);
        if ("python".equals(trimmed)) names.add("python3");
        else if ("python3".equals(trimmed)) names.add("python");
        else if ("node".equals(trimmed)) names.add("nodejs");
        else if ("nodejs".equals(trimmed)) names.add("node");

        String[] searchDirs = {"bin", "usr/bin", "sbin", "usr/sbin", "usr/local/bin"};
        for (String relDir : searchDirs) {
            for (String candidateName : names) {
                File candidate = new File(new File(prefixDir, relDir), candidateName);
                if (candidate.exists() || isSymbolicLinkSafe(candidate)) {
                    File resolved = resolveGuestFile(prefixDir, candidate);
                    if (resolved != null && resolved.exists()) return resolved;
                }
            }
        }
        return null;
    }

    @NonNull
    List<String> buildExecutionCommand(@NonNull UserlandEnvironment env,
                                       @NonNull ProotCommandBuilder prootBuilder,
                                       @NonNull BootstrapInstaller installer,
                                       @NonNull String binaryNameOrPath,
                                       @Nullable List<String> args,
                                       @Nullable File workspaceDir) {
        return buildExecutionCommandInternal(env, prootBuilder, installer, binaryNameOrPath, args, workspaceDir, 0);
    }

    @NonNull
    List<String> buildHostShellCommand(@NonNull UserlandEnvironment env,
                                       @NonNull ProotCommandBuilder prootBuilder,
                                       @NonNull BootstrapInstaller installer,
                                       @Nullable File workspaceDir) {
        List<String> packagedBash = getPackagedShellIfAvailable(env, "bash");
        if (!packagedBash.isEmpty()) return packagedBash;
        List<String> packagedSh = getPackagedShellIfAvailable(env, "sh");
        if (!packagedSh.isEmpty()) return packagedSh;

        File prefixDir = env.getPrefixDir();
        for (String shellName : new String[]{"bash", "sh"}) {
            File candidate = resolveUserlandBinary(env, shellName);
            if (candidate != null && isValidElfExecutable(candidate) && isValidHostShellTarget(candidate)) {
                ensureTargetExecutable(prefixDir, candidate);
                if (env.getSdkInt() < 29) {
                    List<String> direct = new ArrayList<>();
                    direct.add(candidate.getAbsolutePath());
                    direct.add("-l");
                    return direct;
                }
                if (canExecuteViaSystemLinker(candidate)) {
                    String linker = resolveSystemDynamicLinkerPath(readElfClass(candidate), readElfInterpreter(candidate));
                    if (linker != null) {
                        List<String> linked = new ArrayList<>();
                        linked.add(linker);
                        linked.add(candidate.getAbsolutePath());
                        linked.add("-l");
                        return linked;
                    }
                }
            }
        }

        String shellPath = "/system/bin/sh";
        if (!new File(shellPath).exists()) {
            String osName = System.getProperty("os.name", "").toLowerCase(Locale.US);
            if (osName.contains("win")) shellPath = "cmd.exe";
            else if (new File("/bin/sh").exists()) shellPath = "/bin/sh";
        }
        List<String> fallback = new ArrayList<>();
        fallback.add(shellPath);
        if (new File(shellPath).exists()) fallback.add("-l");
        if (workspaceDir != null && installer.isInstalled(env) && !prootBuilder.isProotAvailable(env, this)) {
            if (!hasPermissionsStamp(prefixDir)) ensureExecutablePermissions(prefixDir);
        }
        return fallback;
    }

    private List<String> getPackagedShellIfAvailable(@NonNull UserlandEnvironment env, @NonNull String name) {
        File packaged = getPackagedBinary(env, name);
        if (packaged == null) return Collections.emptyList();
        List<String> cmd = new ArrayList<>();
        cmd.add(packaged.getAbsolutePath());
        cmd.add("-l");
        return cmd;
    }

    @NonNull
    private List<String> buildExecutionCommandInternal(@NonNull UserlandEnvironment env,
                                                       @NonNull ProotCommandBuilder prootBuilder,
                                                       @NonNull BootstrapInstaller installer,
                                                       @NonNull String binaryNameOrPath,
                                                       @Nullable List<String> args,
                                                       @Nullable File workspaceDir,
                                                       int depth) {
        if (depth > MAX_EXEC_ROUTING_DEPTH || binaryNameOrPath.trim().isEmpty()) {
            return Collections.emptyList();
        }
        String trimmed = binaryNameOrPath.trim();
        String baseName = new File(trimmed).getName();
        File prefixDir = env.getPrefixDir();
        File resolved = resolveUserlandBinary(env, trimmed);

        if (resolved == null && trimmed.startsWith("/")) {
            File direct = new File(trimmed);
            if (direct.exists() && direct.isFile()) resolved = direct;
        }

        String elfInterp = (resolved != null && isValidElfExecutable(resolved)) ? readElfInterpreter(resolved) : null;
        boolean explicitBionicLinkerElf = elfInterp != null
                && (elfInterp.startsWith("/system/bin/linker") || elfInterp.startsWith("/apex/"));

        if (!explicitBionicLinkerElf
                && prootBuilder.isProotAvailable(env, this) && installer.isInstalled(env)
                && !isHostSystemPath(trimmed)
                && (resolved != null && isPathWithinDirectory(resolved, prefixDir))) {
            String guestExec = toGuestCommandPath(prefixDir, resolved, trimmed);
            if (guestExec != null) {
                List<String> guestCmd = new ArrayList<>();
                guestCmd.add(guestExec);
                if (args != null) guestCmd.addAll(args);
                String workDir = (workspaceDir != null) ? "/workspace" : "/root";
                return prootBuilder.buildProotCommand(
                        prootBuilder.getProotBinary(env),
                        prefixDir.getAbsolutePath(),
                        workspaceDir,
                        env.getHomeDir(),
                        workDir,
                        guestCmd,
                        this
                );
            }
        }

        File packaged = getPackagedBinary(env, baseName);
        if (packaged != null) {
            List<String> cmd = new ArrayList<>();
            cmd.add(packaged.getAbsolutePath());
            if (args != null) cmd.addAll(args);
            return cmd;
        }

        if (resolved != null && resolved.exists()) {
            ensureTargetExecutable(prefixDir, resolved);
            String[] shebang = readShebang(resolved);
            if (shebang != null) {
                String interp = shebang[0];
                String interpArg = shebang[1];
                String nextTarget = interp;
                List<String> nextArgs = new ArrayList<>();
                if ("env".equals(new File(interp).getName()) && interpArg != null && !interpArg.trim().isEmpty()) {
                    String[] parts = interpArg.trim().split("\\s+", 2);
                    nextTarget = parts[0];
                    if (parts.length > 1 && !parts[1].isEmpty()) nextArgs.add(parts[1]);
                } else if (interpArg != null && !interpArg.isEmpty()) {
                    nextArgs.add(interpArg);
                }
                nextArgs.add(resolved.getAbsolutePath());
                if (args != null) nextArgs.addAll(args);
                return buildExecutionCommandInternal(env, prootBuilder, installer, nextTarget, nextArgs, workspaceDir, depth + 1);
            }

            if (isValidElfExecutable(resolved)) {
                if (env.getSdkInt() < 29 || isWithinAppExecutionBoundary(env, resolved)) {
                    List<String> direct = new ArrayList<>();
                    direct.add(resolved.getAbsolutePath());
                    if (args != null) direct.addAll(args);
                    return direct;
                }
                if (canExecuteViaSystemLinker(resolved)) {
                    String linker = resolveSystemDynamicLinkerPath(readElfClass(resolved), elfInterp);
                    if (linker != null) {
                        List<String> linked = new ArrayList<>();
                        linked.add(linker);
                        linked.add(resolved.getAbsolutePath());
                        if (args != null) linked.addAll(args);
                        return linked;
                    }
                }
                if (prootBuilder.isProotAvailable(env, this)) {
                    String guestExec = toGuestCommandPath(prefixDir, resolved, trimmed);
                    if (guestExec != null) {
                        List<String> guestCmd = new ArrayList<>();
                        guestCmd.add(guestExec);
                        if (args != null) guestCmd.addAll(args);
                        return prootBuilder.buildProotCommand(
                                prootBuilder.getProotBinary(env),
                                prefixDir.getAbsolutePath(),
                                workspaceDir,
                                env.getHomeDir(),
                                workspaceDir != null ? "/workspace" : "/root",
                                guestCmd,
                                this
                        );
                    }
                }
            }
        }

        if ("sh".equals(baseName) || "bash".equals(baseName)) {
            File sysSh = new File("/system/bin/sh");
            String fallbackSh = sysSh.exists() ? sysSh.getAbsolutePath()
                    : (new File("/bin/sh").exists() ? "/bin/sh" : null);
            if (fallbackSh == null && !new File("/system/bin").isDirectory() && env.getSdkInt() >= 29) {
                fallbackSh = "/system/bin/sh";
            }
            if (fallbackSh != null) {
                List<String> cmd = new ArrayList<>();
                cmd.add(fallbackSh);
                if (args != null) cmd.addAll(args);
                return cmd;
            }
        }
        return Collections.emptyList();
    }

    @Nullable
    String readSymlinkOrFallbackTarget(@NonNull File file) {
        try {
            Path path = file.toPath();
            if (Files.isSymbolicLink(path)) {
                return Files.readSymbolicLink(path).toString().replace('\\', '/');
            }
        } catch (Throwable ignored) {
        }
        if (file.isFile() && file.length() > 0 && file.length() < 256 && !isElfBinary(file) && !startsWithShebang(file)) {
            try (FileInputStream fis = new FileInputStream(file)) {
                byte[] buf = new byte[(int) file.length()];
                int n = fis.read(buf);
                if (n > 0) {
                    String text = new String(buf, 0, n, StandardCharsets.UTF_8).trim();
                    if (!text.isEmpty() && !text.contains("\n") && !text.contains("\r") && !text.contains("\0")
                            && !text.contains(" ")) {
                        File parent = file.getParentFile();
                        if (text.startsWith("/") || text.startsWith("./") || text.startsWith("../")
                                || (parent != null && new File(parent, text).exists())) {
                            return text;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    static boolean isSymbolicLinkSafe(@NonNull File file) {
        try {
            return Files.isSymbolicLink(file.toPath());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isAllowedSystemBinaryPath(@NonNull String posixPath) {
        return posixPath.startsWith("/system/bin/")
                || posixPath.startsWith("/system/xbin/")
                || posixPath.startsWith("/apex/")
                || posixPath.startsWith("/vendor/bin/")
                || posixPath.startsWith("/vendor/xbin/")
                || posixPath.startsWith("/product/bin/");
    }

    @Nullable
    private static String toGuestCommandPath(@NonNull File prefixDir, @Nullable File resolvedHost, @NonNull String fallback) {
        if (resolvedHost != null) {
            String canonicalPrefix = normalizeCanonicalPath(prefixDir);
            String canonicalHost = normalizeCanonicalPath(resolvedHost);
            if (canonicalPrefix != null && canonicalHost != null) {
                if (canonicalHost.equals(canonicalPrefix)) return "/";
                String prefixSlash = canonicalPrefix + File.separator;
                if (canonicalHost.startsWith(prefixSlash)) {
                    return "/" + canonicalHost.substring(prefixSlash.length()).replace('\\', '/');
                }
            }
        }
        return fallback.startsWith("/") ? fallback : null;
    }

    private static boolean isHostSystemPath(@NonNull String path) {
        return path.startsWith("/system/") || path.startsWith("/apex/") || path.startsWith("/vendor/");
    }

    @Nullable
    private static File mapGuestPathToHost(@NonNull File prefixDir, @NonNull String guestAbsPath) {
        String clean = guestAbsPath.replace('\\', '/');
        while (clean.startsWith("/")) clean = clean.substring(1);
        if (clean.isEmpty()) return prefixDir;
        File candidate = new File(prefixDir, clean);
        if (isPathWithinDirectory(candidate, prefixDir) && (candidate.exists() || isSymbolicLinkSafe(candidate))) {
            return candidate;
        }
        if (clean.startsWith("usr/")) {
            File stripped = new File(prefixDir, clean.substring("usr/".length()));
            if (isPathWithinDirectory(stripped, prefixDir)) return stripped;
        }
        return isPathWithinDirectory(candidate, prefixDir) ? candidate : null;
    }

    private static boolean isPathWithinDirectory(@NonNull File file, @NonNull File dir) {
        String dirPath = normalizeCanonicalPath(dir);
        String filePath = normalizeCanonicalPathAllowMissingLeaf(file);
        return dirPath != null && filePath != null && isNormalizedPathUnder(filePath, dirPath);
    }

    private static boolean isNormalizedPathUnder(@NonNull String path, @NonNull String dir) {
        if (path.equals(dir)) return true;
        String prefix = dir.endsWith(File.separator) ? dir : dir + File.separator;
        if (path.startsWith(prefix)) return true;
        if (File.separatorChar == '\\') {
            String pLower = path.toLowerCase(Locale.US);
            String dLower = prefix.toLowerCase(Locale.US);
            return pLower.equals(dir.toLowerCase(Locale.US)) || pLower.startsWith(dLower);
        }
        return false;
    }

    @Nullable
    private static String normalizeCanonicalPath(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (Exception ignored) {
            return file.getAbsolutePath();
        }
    }

    @Nullable
    private static String normalizeCanonicalPathAllowMissingLeaf(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (Exception ignored) {
            File parent = file.getParentFile();
            if (parent != null) {
                try {
                    return new File(parent.getCanonicalPath(), file.getName()).getAbsolutePath();
                } catch (Exception ignored2) {
                }
            }
            return file.getAbsolutePath();
        }
    }

    private static boolean startsWithShebang(@Nullable File file) {
        if (file == null || !file.isFile() || file.length() < 3) return false;
        try (FileInputStream fis = new FileInputStream(file)) {
            return fis.read() == '#' && fis.read() == '!';
        } catch (Exception ignored) {
            return false;
        }
    }

    @Nullable
    private static String[] readShebang(@NonNull File file) {
        if (!startsWithShebang(file)) return null;
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String firstLine = reader.readLine();
            if (firstLine == null || !firstLine.startsWith("#!")) return null;
            String rest = firstLine.substring(2).trim();
            if (rest.isEmpty()) return null;
            int spaceIdx = rest.indexOf(' ');
            int tabIdx = rest.indexOf('\t');
            int splitIdx = (spaceIdx >= 0 && tabIdx >= 0) ? Math.min(spaceIdx, tabIdx) : Math.max(spaceIdx, tabIdx);
            if (splitIdx < 0) return new String[]{rest, null};
            String interp = rest.substring(0, splitIdx).trim();
            String optArg = rest.substring(splitIdx + 1).trim();
            return new String[]{interp, optArg.isEmpty() ? null : optArg};
        } catch (Exception ignored) {
            return null;
        }
    }

    private static int readUInt16(byte[] buf, int offset, boolean littleEndian) {
        int b0 = buf[offset] & 0xFF;
        int b1 = buf[offset + 1] & 0xFF;
        return littleEndian ? (b0 | (b1 << 8)) : ((b0 << 8) | b1);
    }

    private static long readUInt32(byte[] buf, int offset, boolean littleEndian) {
        long b0 = buf[offset] & 0xFFL;
        long b1 = buf[offset + 1] & 0xFFL;
        long b2 = buf[offset + 2] & 0xFFL;
        long b3 = buf[offset + 3] & 0xFFL;
        return littleEndian
                ? (b0 | (b1 << 8) | (b2 << 16) | (b3 << 24))
                : ((b0 << 24) | (b1 << 16) | (b2 << 8) | b3);
    }

    private static long readUInt64(byte[] buf, int offset, boolean littleEndian) {
        long res = 0;
        if (littleEndian) {
            for (int i = 0; i < 8; i++) res |= (buf[offset + i] & 0xFFL) << (8 * i);
        } else {
            for (int i = 0; i < 8; i++) res = (res << 8) | (buf[offset + i] & 0xFFL);
        }
        return res;
    }
}
