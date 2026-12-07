package com.cocode.vcode.ide.core.terminal.userland;

import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.util.regex.Pattern;

/**
 * Configures the rootless Linux userland directory hierarchy, shell profiles,
 * {@code pkg} script, library symlinks, and cleanup routines inside {@code $PREFIX}.
 */
final class BootstrapInstaller {

    // Matches default PS1 lines in /etc/profile (and any stacked '# ' / 'export ' prefixes left by older builds)
    private static final Pattern DEFAULT_PS1_LINE_PATTERN = Pattern.compile(
            "(?m)^([\\t ]*)(?:(?:#|export)[\\t ]+)*" + Pattern.quote("PS1='\\h:\\w\\$ '") + "[\\t ]*$"
    );
    private static final Pattern COMMENTED_NOOP_LINE_PATTERN = Pattern.compile(
            "(?m)^([\\t ]*)(?:#[\\t ]*)+:[\\t ]*$"
    );

    boolean isInstalled(@NonNull UserlandEnvironment env) {
        File prefix = env.getPrefixDir();
        if (!prefix.exists() || !prefix.isDirectory()) return false;
        if (!isBootstrapVersionCurrent(prefix)) return false;
        if (new File(prefix, ".installed").exists()) return true;
        return new File(env.getDpkgDir(), "status").exists();
    }

    private boolean isBootstrapVersionCurrent(@NonNull File prefix) {
        File versionFile = new File(prefix, ".version");
        if (!versionFile.exists()) return false;
        try (BufferedReader reader = new BufferedReader(new FileReader(versionFile))) {
            String version = reader.readLine();
            return UserlandBootstrapManager.BOOTSTRAP_VERSION.equals(version != null ? version.trim() : "");
        } catch (Exception ignored) {
            return false;
        }
    }

    void createDirectories(@NonNull UserlandEnvironment env) {
        env.getPrefixDir().mkdirs();
        env.getBinDir().mkdirs();
        env.getLibDir().mkdirs();
        env.getEtcDir().mkdirs();
        env.getTmpDir().mkdirs();
        env.getDpkgDir().mkdirs();
        env.getHomeDir().mkdirs();
    }

    boolean uninstallBootstrap(@NonNull UserlandEnvironment env, @NonNull BootstrapDownloader downloader) {
        downloader.cancelInstall();
        File prefixDir = env.getPrefixDir();
        cleanBootstrapSystemDirectories(prefixDir);
        boolean prefixDeleted = deleteRecursively(prefixDir);
        boolean homeDeleted = deleteRecursively(env.getHomeDir());
        return prefixDeleted && homeDeleted;
    }

    boolean uninstall(@NonNull UserlandEnvironment env) {
        return deleteRecursively(env.getPrefixDir()) && deleteRecursively(env.getHomeDir());
    }

    void initializeMinimalEnvironment(@NonNull UserlandEnvironment env,
                                      @NonNull SelinuxExecutionGate gate) throws IOException {
        createDirectories(env);
        ensureBaseEnvironment(env, gate);
        File prefixDir = env.getPrefixDir();
        File marker = new File(prefixDir, ".installed");
        if (!marker.exists()) marker.createNewFile();
        try (FileWriter vw = new FileWriter(new File(prefixDir, ".version"))) {
            vw.write(UserlandBootstrapManager.BOOTSTRAP_VERSION);
        }
    }

    void ensureBaseEnvironment(@NonNull UserlandEnvironment env) throws IOException {
        ensureBaseEnvironment(env, new SelinuxExecutionGate());
    }

    void ensureBaseEnvironment(@NonNull UserlandEnvironment env,
                               @NonNull SelinuxExecutionGate gate) throws IOException {
        File prefixDir = env.getPrefixDir();
        File binDir = env.getBinDir();
        File libDir = env.getLibDir();
        File etcDir = env.getEtcDir();
        File dpkgDir = env.getDpkgDir();
        File tmpDir = env.getTmpDir();

        prefixDir.mkdirs();
        binDir.mkdirs();
        libDir.mkdirs();
        etcDir.mkdirs();
        dpkgDir.mkdirs();
        tmpDir.mkdirs();
        tmpDir.setReadable(true, false);
        tmpDir.setWritable(true, false);
        tmpDir.setExecutable(true, false);

        new File(prefixDir, "workspace").mkdirs();
        new File(prefixDir, "root").mkdirs();
        new File(prefixDir, "dev").mkdirs();
        File guestDevPts = new File(prefixDir, "dev/pts");
        guestDevPts.mkdirs();
        guestDevPts.setReadable(true, false);
        guestDevPts.setWritable(true, false);
        guestDevPts.setExecutable(true, false);
        new File(prefixDir, "proc").mkdirs();
        new File(prefixDir, "sys").mkdirs();
        new File(prefixDir, "storage").mkdirs();
        new File(prefixDir, "sdcard").mkdirs();
        new File(prefixDir, "system").mkdirs();
        new File(prefixDir, "apex").mkdirs();
        new File(prefixDir, "vendor").mkdirs();
        File guestLinkerConfig = new File(prefixDir, "linkerconfig");
        guestLinkerConfig.mkdirs();
        File dummyLdConfig = new File(guestLinkerConfig, "ld.config.txt");
        if (!dummyLdConfig.exists()) {
            try {
                dummyLdConfig.createNewFile();
            } catch (IOException ignored) {
            }
        }

        writeIfMissing(new File(etcDir, "resolv.conf"), "nameserver 8.8.8.8\nnameserver 1.1.1.1\n");
        writeIfMissing(new File(etcDir, "hosts"),
                "127.0.0.1 localhost\n::1 localhost ip6-localhost ip6-loopback\n");
        writeGitSafeDirectory(new File(etcDir, "gitconfig"));
        File homeDir = env.getHomeDir();
        if (!homeDir.exists()) homeDir.mkdirs();
        writeGitSafeDirectory(new File(homeDir, ".gitconfig"));

        writeShellProfiles(prefixDir, etcDir, homeDir);
        writePkgScript(new File(binDir, "pkg"));

        File statusFile = new File(dpkgDir, "status");
        writeIfMissing(statusFile, "Package: base-files\nStatus: install ok installed\nVersion: "
                + UserlandBootstrapManager.BOOTSTRAP_VERSION + "\n\n");

        configureShellLinks(prefixDir, binDir, env.getBashFile(), gate);
        gate.ensureExecutablePermissions(prefixDir);
        linkNativeTalloc(env.getNativeLibraryDir(), libDir);
    }

    void cleanBootstrapSystemDirectories(@NonNull File prefixDir) {
        String[] systemDirs = {"bin", "lib", "etc", "sbin", "usr", "var", "share"};
        for (String dirName : systemDirs) {
            deleteRecursively(new File(prefixDir, dirName));
        }
        UserlandTarExtractor.deleteOrUnlink(new File(prefixDir, ".installed"));
        UserlandTarExtractor.deleteOrUnlink(new File(prefixDir, ".version"));
    }

    private void configureShellLinks(@NonNull File prefixDir,
                                     @NonNull File binDir,
                                     @NonNull File bashFile,
                                     @NonNull SelinuxExecutionGate gate) throws IOException {
        File shFile = new File(binDir, "sh");
        boolean shIsElf = gate.isElfBinaryInPrefix(prefixDir, shFile);
        boolean bashIsElf = gate.isElfBinaryInPrefix(prefixDir, bashFile);

        if (shIsElf && !bashIsElf) {
            File shResolved = gate.resolveGuestFile(prefixDir, shFile);
            boolean shIsBusybox = shResolved != null && "busybox".equals(shResolved.getName());
            UserlandTarExtractor.deleteOrUnlink(bashFile);
            if (shIsBusybox) {
                try (FileWriter writer = new FileWriter(bashFile)) {
                    writer.write("#!/bin/sh\nexec /bin/sh \"$@\"\n");
                }
                bashFile.setExecutable(true, false);
            } else {
                UserlandTarExtractor.createSymlink("sh", bashFile);
            }
        } else if (bashIsElf && !shIsElf) {
            UserlandTarExtractor.deleteOrUnlink(shFile);
            UserlandTarExtractor.createSymlink("bash", shFile);
        } else if (!shIsElf && !bashIsElf) {
            File systemSh = new File("/system/bin/sh");
            if (systemSh.exists()) {
                if (shFile.exists() && !shFile.canExecute()) {
                    UserlandTarExtractor.deleteOrUnlink(shFile);
                }
                if (!shFile.exists()) {
                    if (!UserlandTarExtractor.createSymlink(systemSh.getAbsolutePath(), shFile)) {
                        UserlandTarExtractor.deleteOrUnlink(shFile);
                        try (FileWriter writer = new FileWriter(shFile)) {
                            writer.write("#!/system/bin/sh\nexec /system/bin/sh \"$@\"\n");
                        }
                    }
                }
                if (SelinuxExecutionGate.isSymbolicLinkSafe(bashFile)
                        || (bashFile.exists() && !gate.isValidHostShellTarget(bashFile))) {
                    UserlandTarExtractor.deleteOrUnlink(bashFile);
                }
                if (!bashFile.exists()) {
                    try (FileWriter writer = new FileWriter(bashFile)) {
                        writer.write("#!/system/bin/sh\nexec /system/bin/sh \"$@\"\n");
                    }
                    bashFile.setExecutable(true, false);
                }
            } else {
                if (!shFile.exists()) {
                    UserlandTarExtractor.deleteOrUnlink(shFile);
                    try (FileWriter writer = new FileWriter(shFile)) {
                        writer.write("#!/bin/sh\necho 'VCode Linux Userland'\n");
                    }
                }
                if (!bashFile.exists()) {
                    UserlandTarExtractor.createSymlink("sh", bashFile);
                }
            }
        }
    }

    private void linkNativeTalloc(String nativeLibDirPath, @NonNull File libDir) {
        if (nativeLibDirPath == null) return;
        File nativeTalloc = new File(new File(nativeLibDirPath), "libtalloc.so");
        if (!nativeTalloc.exists()) return;
        for (String name : new String[]{"libtalloc.so", "libtalloc.so.2"}) {
            File dst = new File(libDir, name);
            if (!dst.exists()) {
                if (!UserlandTarExtractor.createSymlink(nativeTalloc.getAbsolutePath(), dst)) {
                    PlatformFileOps.copyFile(nativeTalloc, dst);
                }
            }
        }
    }

    void refreshShellProfiles(@NonNull UserlandEnvironment env) {
        File prefixDir = env.getPrefixDir();
        File etcDir = env.getEtcDir();
        if (!etcDir.exists()) etcDir.mkdirs();
        File homeDir = env.getHomeDir();
        if (!homeDir.exists()) homeDir.mkdirs();
        writeShellProfiles(prefixDir, etcDir, homeDir);
    }

    private void writeShellProfiles(@NonNull File prefixDir,
                                    @NonNull File etcDir,
                                    @NonNull File homeDir) {
        File profileD = new File(etcDir, "profile.d");
        if (!profileD.exists()) profileD.mkdirs();
        try (FileWriter writer = new FileWriter(new File(profileD, "vcode.sh"))) {
            writer.write("# VCode Desktop Terminal Environment\n");
            writer.write("export PREFIX=\"${PREFIX:-/usr}\"\n");
            writer.write("export PATH=\"/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:$PREFIX/bin:$PATH\"\n");
            writer.write("export LD_LIBRARY_PATH=\"/usr/lib:/lib\"\n");
            writer.write("export TMPDIR=\"/tmp\"\n");
            writer.write("export TERM=\"xterm-256color\"\n");
            writer.write("export LANG=\"C.UTF-8\"\n");
            writer.write("export LC_ALL=\"C.UTF-8\"\n");
            writer.write("export HOME=\"${HOME:-/workspace}\"\n");
            writer.write("export HISTFILE=\"${HISTFILE:-/workspace/.vcode/terminal/history}\"\n");
            writer.write("export HISTSIZE=1000\n");
            writer.write("export HISTFILESIZE=1000\n");
            writer.write("export XDG_CACHE_HOME=\"/root/.cache\"\n");
            writer.write("export XDG_CONFIG_HOME=\"/root/.config\"\n");
            writer.write("export XDG_DATA_HOME=\"/root/.local/share\"\n");
            writer.write("export NPM_CONFIG_CACHE=\"/root/.npm\"\n");
            writer.write("export PIP_CACHE_DIR=\"/root/.cache/pip\"\n");
            writer.write("export GIT_DISCOVERY_ACROSS_FILESYSTEM=1\n");
            writer.write("export GIT_CONFIG_PARAMETERS=\"'safe.directory=*'\"\n\n");
            writer.write("_vcode_root=\"$(command cd \"$HOME\" 2>/dev/null && pwd -P)\"\n");
            writer.write("[ -n \"$_vcode_root\" ] || _vcode_root=\"$HOME\"\n\n");
            writer.write("_vcode_prompt_dir() {\n");
            writer.write("    pname=\"${VCODE_PROJECT_NAME:-vcode}\"\n");
            writer.write("    case \"$PWD\" in\n");
            writer.write("        \"$HOME\"|\"$_vcode_root\") printf \"%s:~\" \"$pname\" ;;\n");
            writer.write("        \"$HOME\"/*) printf \"%s/%s:~\" \"$pname\" \"${PWD#$HOME/}\" ;;\n");
            writer.write("        \"$_vcode_root\"/*) printf \"%s/%s:~\" \"$pname\" \"${PWD#$_vcode_root/}\" ;;\n");
            writer.write("        *) printf \"%s:%s\" \"$pname\" \"$PWD\" ;;\n");
            writer.write("    esac\n}\n\n");
            writer.write("_vcode_update_prompt() {\n");
            writer.write("    if [ -n \"$BASH_VERSION\" ]; then\n");
            writer.write("        PS1='\\[\\033[01;32m\\]$(_vcode_prompt_dir)\\[\\033[00m\\]$ '\n");
            writer.write("    elif [ -n \"$KSH_VERSION\" ]; then\n");
            writer.write("        PS1=$(printf '\\001\\r\\001\\033[01;32m\\001%s\\001\\033[00m\\001$ ' \"$(_vcode_prompt_dir)\")\n");
            writer.write("    else\n");
            writer.write("        PS1=$(printf '\\\\[\\033[01;32m\\\\]%s\\\\[\\033[00m\\\\]$ ' \"$(_vcode_prompt_dir)\")\n");
            writer.write("    fi\n    export PS1\n}\n_vcode_update_prompt\n\n");
            writer.write("cd() {\n");
            writer.write("    while [ $# -gt 0 ]; do\n");
            writer.write("        case \"$1\" in\n");
            writer.write("            -P|-L) shift ;;\n");
            writer.write("            --) shift; break ;;\n");
            writer.write("            *) break ;;\n");
            writer.write("        esac\n");
            writer.write("    done\n");
            writer.write("    target=\"${1:-$_vcode_root}\"\n");
            writer.write("    if [ \"$target\" = \"-\" ]; then\n");
            writer.write("        if [ -z \"$OLDPWD\" ]; then\n");
            writer.write("            echo \"cd: OLDPWD not set\" >&2\n");
            writer.write("            return 1\n");
            writer.write("        fi\n");
            writer.write("        target=\"$OLDPWD\"\n");
            writer.write("    fi\n");
            writer.write("    if [ ! -e \"$target\" ]; then\n");
            writer.write("        echo \"cd: $target: No such file or directory\" >&2\n");
            writer.write("        return 1\n");
            writer.write("    fi\n");
            writer.write("    if [ ! -d \"$target\" ]; then\n");
            writer.write("        echo \"cd: $target: Not a directory\" >&2\n");
            writer.write("        return 1\n");
            writer.write("    fi\n");
            writer.write("    newdir=\"$(command cd -- \"$target\" 2>/dev/null && pwd -P)\"\n");
            writer.write("    if [ -z \"$newdir\" ]; then echo \"cd: $target: No such file or directory\" >&2; return 1; fi\n");
            writer.write("    case \"$newdir\" in\n");
            writer.write("        \"$_vcode_root\"|\"$_vcode_root\"/*) command cd -- \"$newdir\" || return 1; _vcode_update_prompt ;;\n");
            writer.write("        *) echo \"cd: permission denied: directory navigation is restricted to project workspace\" >&2; command cd -- \"$_vcode_root\" 2>/dev/null; _vcode_update_prompt; return 1 ;;\n");
            writer.write("    esac\n}\n\n");
            writer.write("alias python='python3 2>/dev/null || python'\n");
            writer.write("alias pip='pip3 2>/dev/null || pip'\n");
            writer.write("alias ls='ls --color=auto 2>/dev/null || ls'\n");
            writer.write("alias ll='ls -lah 2>/dev/null || ls -l'\n");
            writer.write("alias grep='grep --color=auto 2>/dev/null || grep'\n");
        } catch (IOException ignored) {
        }

        File profileFile = new File(etcDir, "profile");
        try {
            if (profileFile.exists()) {
                String profileContent = PlatformFileOps.readFile(profileFile);
                if (profileContent == null) {
                    profileContent = "";
                }
                // Replace with POSIX ':' no-op instead of '#' so if/then/elif/else blocks never become empty
                String repairedContent = DEFAULT_PS1_LINE_PATTERN.matcher(profileContent).replaceAll("$1:");
                repairedContent = COMMENTED_NOOP_LINE_PATTERN.matcher(repairedContent).replaceAll("$1:");
                boolean modified = !repairedContent.equals(profileContent);
                profileContent = repairedContent;
                if (!profileContent.contains("vcode.sh")) {
                    profileContent += "\nif [ -f /etc/profile.d/vcode.sh ]; then . /etc/profile.d/vcode.sh; fi\n";
                    modified = true;
                }
                if (modified) {
                    try (FileWriter writer = new FileWriter(profileFile)) {
                        writer.write(profileContent);
                    }
                }
            } else {
                try (FileWriter writer = new FileWriter(profileFile)) {
                    writer.write("export PATH=\"/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\"\n");
                    writer.write("export PAGER=\"less\"\nexport CHARSET=\"UTF-8\"\nexport LANG=\"C.UTF-8\"\numask 022\n\n");
                    writer.write("for script in /etc/profile.d/*.sh ; do\n    if [ -r \"$script\" ] ; then . \"$script\"; fi\ndone\n");
                }
            }
        } catch (IOException ignored) {
        }

        String sourceHook = "if [ -f /etc/profile.d/vcode.sh ]; then\n    . /etc/profile.d/vcode.sh\nfi\n";
        writeAlways(new File(etcDir, "bash.bashrc"), sourceHook);
        File rootDir = new File(prefixDir, "root");
        if (!rootDir.exists()) rootDir.mkdirs();
        writeAlways(new File(rootDir, ".profile"), sourceHook);
        writeAlways(new File(homeDir, ".profile"), sourceHook);
    }

    private void writePkgScript(@NonNull File pkgScript) {
        try (FileWriter writer = new FileWriter(pkgScript)) {
            writer.write("#!/bin/sh\nPREFIX=\"${PREFIX:-/usr}\"\nSTATUS_FILE=\"/var/lib/dpkg/status\"\n\n");
            writer.write("case \"$1\" in\n");
            writer.write("  bootstrap) echo \"Linux terminal environment is already installed and active.\"; exit 0 ;;\n");
            writer.write("  install|add|i) shift; if command -v apk >/dev/null 2>&1; then\n");
            writer.write("      pkgs=\"\"; for p in \"$@\"; do case \"$p\" in\n");
            writer.write("        python) pkgs=\"$pkgs python3 py3-pip\" ;; python-pip|pip) pkgs=\"$pkgs py3-pip\" ;;\n");
            writer.write("        node) pkgs=\"$pkgs nodejs npm\" ;; gcc|build-essential) pkgs=\"$pkgs build-base\" ;;\n");
            writer.write("        *) pkgs=\"$pkgs $p\" ;; esac; done\n");
            writer.write("      apk add $pkgs; ret=$?\n");
            writer.write("      [ -f /usr/bin/python3 ] && [ ! -f /usr/bin/python ] && ln -sf /usr/bin/python3 /usr/bin/python 2>/dev/null || true\n");
            writer.write("      [ -f /usr/bin/pip3 ] && [ ! -f /usr/bin/pip ] && ln -sf /usr/bin/pip3 /usr/bin/pip 2>/dev/null || true\n");
            writer.write("      exit $ret\n    elif command -v apt-get >/dev/null 2>&1; then exec apt-get install -y \"$@\"; fi\n");
            writer.write("    for p in \"$@\"; do echo \"[pkg] Installing package: $p...\"; printf \"Package: %s\\nStatus: install ok installed\\nVersion: 1.0.0\\n\\n\" \"$p\" >> \"$STATUS_FILE\"; done ;;\n");
            writer.write("  uninstall|remove|rm) shift; command -v apk >/dev/null 2>&1 && exec apk del \"$@\"; command -v apt-get >/dev/null 2>&1 && exec apt-get remove -y \"$@\" ;;\n");
            writer.write("  list|list-installed|ls) command -v apk >/dev/null 2>&1 && exec apk list -I; command -v dpkg-query >/dev/null 2>&1 && exec dpkg-query -l\n");
            writer.write("    [ -f \"$STATUS_FILE\" ] && grep \"^Package:\" \"$STATUS_FILE\" || echo \"  No packages installed yet.\" ;;\n");
            writer.write("  update|refresh) command -v apk >/dev/null 2>&1 && exec apk update; command -v apt-get >/dev/null 2>&1 && exec apt-get update ;;\n");
            writer.write("  upgrade) command -v apk >/dev/null 2>&1 && exec apk upgrade; command -v apt-get >/dev/null 2>&1 && exec apt-get upgrade -y ;;\n");
            writer.write("  search) shift; command -v apk >/dev/null 2>&1 && exec apk search \"$@\"; command -v apt-cache >/dev/null 2>&1 && exec apt-cache search \"$@\" ;;\n");
            writer.write("  help|--help|-h|\"\") echo \"VCode Desktop Package Manager (pkg)\"; echo \"Usage: pkg [install|uninstall|list|search|update|upgrade]\" ;;\n");
            writer.write("  *) echo \"[pkg] Unknown command: $1. Run 'pkg help' for usage.\"; exit 1 ;;\n");
            writer.write("esac\n");
        } catch (IOException ignored) {
        }
        UserlandTarExtractor.setExecutable(pkgScript);
    }

    private void writeGitSafeDirectory(@NonNull File file) {
        writeAlways(file, "[safe]\n\tdirectory = *\n");
    }

    private void writeIfMissing(@NonNull File file, @NonNull String content) throws IOException {
        if (!file.exists()) {
            try (FileWriter writer = new FileWriter(file)) {
                writer.write(content);
            }
        }
    }

    private void writeAlways(@NonNull File file, @NonNull String content) {
        try (FileWriter writer = new FileWriter(file)) {
            writer.write(content);
        } catch (IOException ignored) {
        }
    }

    private boolean deleteRecursively(File file) {
        if (file == null) return true;
        try {
            if (Files.isSymbolicLink(file.toPath())) {
                UserlandTarExtractor.deleteOrUnlink(file);
                return true;
            }
        } catch (Throwable ignored) {
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursively(child);
            }
        }
        UserlandTarExtractor.deleteOrUnlink(file);
        return !file.exists();
    }
}
