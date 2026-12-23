package com.cocode.vcode.ide.core.terminal;

import com.cocode.vcode.ide.core.platform.DeviceEnvironmentPort;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.platform.PtySessionProcess;
import com.cocode.vcode.ide.core.platform.PtyTransport;
import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.platform.WorkspaceStoragePaths;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;

import com.cocode.vcode.ide.core.terminal.userland.UserlandBootstrapManager;
import com.cocode.vcode.ide.core.terminal.userland.UserlandPackageManager;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Manages the authentic desktop-grade pseudo-terminal (PTY) session, stream lifecycle,
 * process signals, window resizing (SIGWINCH), and rootless Linux container environment.
 */
public class TerminalSession {

    public interface TerminalSessionListener {
        void onOutput();
        void onProcessTerminated(int exitCode);
        default void onSessionStarted(boolean running) {}
        default void onCommandExecuted(String command) {}
        default void onCommandFinished(String command, int exitCode) {}
    }

    public static final int SPECIAL_KEY_ESC = 1;
    public static final int SPECIAL_KEY_TAB = 2;
    public static final int SPECIAL_KEY_CTRL_C = 3;
    public static final int SPECIAL_KEY_CTRL_D = 4;
    public static final int SPECIAL_KEY_CTRL_Z = 5;
    public static final int SPECIAL_KEY_CTRL_L = 6;
    public static final int SPECIAL_KEY_ARROW_UP = 7;
    public static final int SPECIAL_KEY_ARROW_DOWN = 8;
    public static final int SPECIAL_KEY_ARROW_LEFT = 9;
    public static final int SPECIAL_KEY_ARROW_RIGHT = 10;
    public static final int SPECIAL_KEY_ENTER = 11;
    public static final int SPECIAL_KEY_BACKSPACE = 12;
    public static final int SPECIAL_KEY_HOME = 13;
    public static final int SPECIAL_KEY_END = 14;
    public static final int SPECIAL_KEY_DELETE = 15;

    public static final int MAX_HISTORY_SIZE = 50;

    private final File projectRoot;
    private final String projectName;
    private final TerminalBuffer buffer;
    private final TerminalEmulator emulator;

    private int initialCols = 80;
    private int initialRows = 24;

    private final StringBuilder currentInput = new StringBuilder();
    private int inputCursorPos = 0;
    private final List<String> history = new ArrayList<>();
    private int historyIndex = -1;
    private volatile File currentDir;
    private volatile String initialBuffer;

    private PtySessionProcess ptyProcess;
    private Process fallbackProcess;
    private InputStream inputStream;
    private OutputStream outputStream;
    private volatile boolean isRunning = false;
    private volatile String lastExecutedCommand = null;
    private volatile boolean isCtrlActive = false;
    private volatile boolean isAltActive = false;
    private Runnable modifierResetListener = null;
    private final java.util.List<TerminalSessionListener> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private TerminalSessionListener legacyListener = null;
    private final AtomicInteger sessionGeneration = new AtomicInteger(0);
    private final AtomicInteger lastNotifiedExitGen = new AtomicInteger(0);
    private final AtomicBoolean isStarting = new AtomicBoolean(false);
    private final AtomicBoolean outputNotifyPending = new AtomicBoolean(false);
    private volatile boolean destroyRequested = false;
    private volatile boolean isUserlandSession = false;

    private static final String[] SAFE_ANDROID_ENV_KEYS = {
            "ANDROID_ROOT",
            "ANDROID_DATA",
            "ANDROID_STORAGE",
            "EXTERNAL_STORAGE",
            "TZ"
    };

    private static final String[] BLOCKED_HOST_ENV_KEYS = {
            "LD_PRELOAD",
            "BOOTCLASSPATH",
            "DEX2OATBOOTCLASSPATH",
            "SYSTEMSERVERCLASSPATH",
            "LD_CONFIG_FILE",
            "ANDROID_ART_ROOT"
    };

    @NonNull
    static Map<String, String> buildBaseEnvironment(@NonNull Map<String, String> hostEnv,
                                                    @NonNull File projectRoot,
                                                    @NonNull File histFile,
                                                    @NonNull String resolvedProjectName,
                                                    @NonNull String prefixPath) {
        Map<String, String> env = new java.util.HashMap<>();
        for (String key : SAFE_ANDROID_ENV_KEYS) {
            String value = hostEnv.get(key);
            if (value != null && !value.isEmpty()) {
                env.put(key, value);
            }
        }
        String currentPath = hostEnv.get("PATH");
        env.put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:"
                + (currentPath != null ? currentPath : "/system/bin:/system/xbin") + ":" + prefixPath + "/bin");
        env.put("HOME", projectRoot.getAbsolutePath());
        env.put("HISTFILE", histFile.getAbsolutePath());
        env.put("HISTSIZE", "1000");
        env.put("HISTFILESIZE", "1000");
        env.put("TERM", "xterm-256color");
        env.put("LANG", "en_US.UTF-8");
        env.put("LC_ALL", "en_US.UTF-8");
        env.put("VCODE_PROJECT_NAME", resolvedProjectName);
        env.put("PYTHONUNBUFFERED", "1");
        env.put("GIT_DISCOVERY_ACROSS_FILESYSTEM", "1");
        env.put("GIT_CONFIG_PARAMETERS", "'safe.directory=*'");
        env.put("PS1", resolvedProjectName + ":~$ ");
        for (String blocked : BLOCKED_HOST_ENV_KEYS) {
            env.remove(blocked);
        }
        return env;
    }

    @NonNull
    static List<String> buildFallbackShellCommand(@Nullable List<String> hostCmdList) {
        List<String> fallbackCmd = new ArrayList<>();
        if (hostCmdList != null && !hostCmdList.isEmpty() && new File(hostCmdList.get(0)).exists()) {
            for (int i = 0; i < hostCmdList.size(); i++) {
                String arg = hostCmdList.get(i);
                // Replace bare login flag with interactive flag when running without a PTY.
                if (i > 0 && "-l".equals(arg)) {
                    fallbackCmd.add("-i");
                } else {
                    fallbackCmd.add(arg);
                }
            }
            if (!fallbackCmd.contains("-i")) {
                String exe = fallbackCmd.get(0);
                if (!exe.toLowerCase(java.util.Locale.US).endsWith("cmd.exe")) {
                    fallbackCmd.add("-i");
                }
            }
            return fallbackCmd;
        }
        String fallbackShell = "/system/bin/sh";
        if (!new File(fallbackShell).exists()) {
            if (new File("/bin/sh").exists()) {
                fallbackShell = "/bin/sh";
            } else if (System.getProperty("os.name", "").toLowerCase(java.util.Locale.US).contains("win")) {
                fallbackShell = "cmd.exe";
            } else {
                fallbackShell = "sh";
            }
        }
        fallbackCmd.add(fallbackShell);
        if (!"cmd.exe".equals(fallbackShell)) {
            fallbackCmd.add("-i");
        }
        return fallbackCmd;
    }

    public void setModifierResetListener(@Nullable Runnable listener) {
        this.modifierResetListener = listener;
    }

    public void setCtrlActive(boolean active) {
        this.isCtrlActive = active;
    }

    public boolean isCtrlActive() {
        return isCtrlActive;
    }

    public void setAltActive(boolean active) {
        this.isAltActive = active;
    }

    public boolean isAltActive() {
        return isAltActive;
    }

    public TerminalSession(@NonNull File projectRoot) {
        this(projectRoot, DeviceEnvironmentPort.Global.get().isDarkTheme());
    }

    public TerminalSession(@NonNull File projectRoot, boolean darkTheme) {
        this.projectRoot = projectRoot;
        this.currentDir = projectRoot;
        this.projectName = PlatformFileOps.getProjectName(projectRoot);
        this.buffer = new TerminalBuffer();
        this.emulator = new TerminalEmulator(buffer);
        this.emulator.setDarkTheme(darkTheme);
        this.emulator.setCprListener(this::writeToProcess);
    }

    /**
     * Compatibility overload; ignores {@code context} and reads night-mode state from
     * {@link DeviceEnvironmentPort}.
     */
    public TerminalSession(@Nullable Object context, @NonNull File projectRoot) {
        this(projectRoot);
    }

    public void addListener(@NonNull TerminalSessionListener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(@Nullable TerminalSessionListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public void setListener(@Nullable TerminalSessionListener listener) {
        if (this.legacyListener != null) {
            listeners.remove(this.legacyListener);
        }
        this.legacyListener = listener;
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    @NonNull
    public TerminalBuffer getBuffer() {
        return emulator != null ? emulator.getActiveBuffer() : buffer;
    }

    @NonNull
    public TerminalEmulator getEmulator() {
        return emulator;
    }

    @NonNull
    public String getProjectName() {
        return projectName;
    }

    public synchronized String getCurrentInput() {
        return currentInput.toString();
    }

    public synchronized int getInputCursorPos() {
        return inputCursorPos;
    }

    public synchronized void setInputCursorPos(int newPos) {
        this.inputCursorPos = Math.max(0, Math.min(newPos, currentInput.length()));
    }

    public synchronized boolean isRunning() {
        return isRunning;
    }

    public synchronized List<String> getHistory() {
        return new ArrayList<>(history);
    }

    public void setHistory(@Nullable List<String> newHistory) {
        this.history.clear();
        if (newHistory != null) {
            int start = Math.max(0, newHistory.size() - MAX_HISTORY_SIZE);
            for (int i = start; i < newHistory.size(); i++) {
                this.history.add(newHistory.get(i));
            }
        }
        this.historyIndex = this.history.size();
    }

    @NonNull
    public File getCurrentDir() {
        return currentDir != null ? currentDir : projectRoot;
    }

    public void setCurrentDir(@Nullable File dir) {
        if (dir != null && dir.exists() && dir.isDirectory()) {
            this.currentDir = dir;
        }
    }

    public void setInitialBuffer(@Nullable String buffer) {
        this.initialBuffer = buffer;
    }

    public void setWindowSize(int cols, int rows) {
        int safeCols = Math.max(20, cols);
        int safeRows = Math.max(4, rows);
        this.initialCols = safeCols;
        this.initialRows = safeRows;
        if (emulator != null) {
            emulator.resize(safeCols, safeRows);
        }
        if (ptyProcess != null) {
            ptyProcess.setWindowSize(safeRows, safeCols);
        }
    }

    private void ensureHostProfile(@NonNull String projectName, @NonNull File projectRoot, @NonNull File histFile, @NonNull Map<String, String> env) {
        try {
            File filesDir = StoragePaths.Global.get().filesDir();
            if (filesDir != null && !filesDir.exists()) {
                filesDir.mkdirs();
            }
            File hostScript = new File(filesDir, "vcode_host.sh");
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(hostScript);
                 java.io.OutputStreamWriter osw = new java.io.OutputStreamWriter(fos, StandardCharsets.UTF_8);
                 java.io.BufferedWriter writer = new java.io.BufferedWriter(osw)) {
                writer.write("export VCODE_PROJECT_NAME=\"" + projectName.replace("\"", "\\\"") + "\"\n");
                writer.write("export HOME=\"" + projectRoot.getAbsolutePath() + "\"\n");
                writer.write("export HISTFILE=\"" + histFile.getAbsolutePath().replace("\"", "\\\"") + "\"\n");
                writer.write("export HISTSIZE=1000\n");
                writer.write("export HISTFILESIZE=1000\n");
                writer.write("export GIT_DISCOVERY_ACROSS_FILESYSTEM=1\n");
                writer.write("export GIT_CONFIG_PARAMETERS=\"'safe.directory=*'\"\n\n");
                writer.write("_vcode_root=\"$(command cd \"$HOME\" 2>/dev/null && pwd -P)\"\n");
                writer.write("[ -n \"$_vcode_root\" ] || _vcode_root=\"$HOME\"\n\n");
                writer.write("_vcode_prompt_dir() {\n");
                writer.write("    pname=\"${VCODE_PROJECT_NAME:-vcode}\"\n");
                writer.write("    case \"$PWD\" in\n");
                writer.write("        \"$HOME\"|\"$_vcode_root\")\n");
                writer.write("            printf \"%s:~\" \"$pname\"\n");
                writer.write("            ;;\n");
                writer.write("        \"$HOME\"/*)\n");
                writer.write("            sub=\"${PWD#$HOME/}\"\n");
                writer.write("            printf \"%s/%s:~\" \"$pname\" \"$sub\"\n");
                writer.write("            ;;\n");
                writer.write("        \"$_vcode_root\"/*)\n");
                writer.write("            sub=\"${PWD#$_vcode_root/}\"\n");
                writer.write("            printf \"%s/%s:~\" \"$pname\" \"$sub\"\n");
                writer.write("            ;;\n");
                writer.write("        *)\n");
                writer.write("            printf \"%s:%s\" \"$pname\" \"$PWD\"\n");
                writer.write("            ;;\n");
                writer.write("    esac\n");
                writer.write("}\n\n");
                writer.write("_vcode_update_prompt() {\n");
                writer.write("    if [ -n \"$BASH_VERSION\" ]; then\n");
                writer.write("        PS1='\\[\\033[01;32m\\]$(_vcode_prompt_dir)\\[\\033[00m\\]$ '\n");
                writer.write("    elif [ -n \"$KSH_VERSION\" ]; then\n");
                writer.write("        PS1=$(printf '\\001\\r\\001\\033[01;32m\\001%s\\001\\033[00m\\001$ ' \"$(_vcode_prompt_dir)\")\n");
                writer.write("    else\n");
                writer.write("        PS1=$(printf '\\\\[\\033[01;32m\\\\]%s\\\\[\\033[00m\\\\]$ ' \"$(_vcode_prompt_dir)\")\n");
                writer.write("    fi\n");
                writer.write("    export PS1\n");
                writer.write("}\n");
                writer.write("_vcode_update_prompt\n\n");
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
                writer.write("    if [ -z \"$newdir\" ]; then\n");
                writer.write("        echo \"cd: $target: No such file or directory\" >&2\n");
                writer.write("        return 1\n");
                writer.write("    fi\n");
                writer.write("    case \"$newdir\" in\n");
                writer.write("        \"$_vcode_root\"|\"$_vcode_root\"/*)\n");
                writer.write("            command cd -- \"$newdir\" || return 1\n");
                writer.write("            _vcode_update_prompt\n");
                writer.write("            ;;\n");
                writer.write("        *)\n");
                writer.write("            echo \"cd: permission denied: directory navigation is restricted to project workspace\" >&2\n");
                writer.write("            command cd -- \"$_vcode_root\" 2>/dev/null\n");
                writer.write("            _vcode_update_prompt\n");
                writer.write("            return 1\n");
                writer.write("            ;;\n");
                writer.write("    esac\n");
                writer.write("}\n");

                // Route userland binaries (bash, python3, node, pkg) through SELinux-permitted boundaries
                UserlandBootstrapManager bootstrap = UserlandBootstrapManager.getInstance();
                if (bootstrap.isInstalled() && !bootstrap.isProotAvailable()) {
                    String[] tools = {"bash", "python3", "python", "node", "nodejs", "pkg"};
                    for (String tool : tools) {
                        List<String> routed = bootstrap.buildExecutionCommand(tool, null, projectRoot);
                        if (!routed.isEmpty() && bootstrap.isExecutionTargetAllowed(routed)) {
                            String argv0 = routed.get(0);
                            if (routed.size() == 1 && ("/system/bin/sh".equals(argv0) || "/bin/sh".equals(argv0))) {
                                continue;
                            }
                            writer.write("\n" + tool + "() {\n    ");
                            for (int i = 0; i < routed.size(); i++) {
                                if (i > 0) writer.write(" ");
                                writer.write(escapeShellArg(routed.get(i)));
                            }
                            writer.write(" \"$@\"\n}\n");
                        }
                    }
                }
            }
            env.put("ENV", hostScript.getAbsolutePath());
        } catch (Throwable ignored) {
        }
    }

    private static String escapeShellArg(String arg) {
        if (arg == null) return "''";
        return "'" + arg.replace("'", "'\\''") + "'";
    }

    /**
     * Spawns an authentic POSIX shell process inside a master/slave PTY synchronously.
     */
    public synchronized void start() {
        if (isRunning) return;
        destroyRequested = false;
        startInternal();
    }

    /**
     * Runs profile setup, PRoot resolution, and PTY spawn on the I/O lane so the Main Thread
     * never blocks on disk I/O or process creation.
     */
    public void startAsync() {
        if (isRunning || !isStarting.compareAndSet(false, true)) {
            return;
        }
        destroyRequested = false;
        IdeScheduler.getInstance().runOnIo(() -> {
            try {
                startInternal();
            } finally {
                isStarting.set(false);
            }
        });
    }

    private void startInternal() {
        try {
            if (destroyRequested) return;
            if (currentDir == null || !currentDir.exists() || !currentDir.isDirectory()) {
                currentDir = projectRoot;
            }
            synchronized (this) {
                currentInput.setLength(0);
                inputCursorPos = 0;
            }

            UserlandBootstrapManager userlandManager = UserlandBootstrapManager.getInstance();
            boolean isUserland = userlandManager.isInstalled();
            String prefixPath = userlandManager.getPrefixDir().getAbsolutePath();

            File hostHistFile = WorkspaceStoragePaths.terminalHistoryFile(projectRoot);
            File terminalDir = hostHistFile.getParentFile();
            if (terminalDir != null && !terminalDir.exists()) {
                terminalDir.mkdirs();
            }

            String resolvedProjectName = (projectName != null && !projectName.trim().isEmpty())
                    ? projectName.trim() : "vcode";
            Map<String, String> env = buildBaseEnvironment(
                    System.getenv(), projectRoot, hostHistFile, resolvedProjectName, prefixPath);
            ensureHostProfile(resolvedProjectName, projectRoot, hostHistFile, env);

            PtySessionProcess p = null;
            Process fallbackProc = null;

            int rows = initialRows >= 4 ? initialRows : 24;
            int cols = initialCols >= 20 ? initialCols : 80;

            if (isUserland) {
                userlandManager.refreshShellProfiles();
            }

            if (destroyRequested) return;

            boolean userlandActive = false;
            // Option A: Rootless Linux PRoot container execution inside PTY
            if (isUserland && userlandManager.isProotAvailable()) {
                try {
                    userlandManager.ensureBaseEnvironment();

                    File prootBin = userlandManager.getProotBinary();
                    File homeDir = userlandManager.getHomeDir();
                    if (!homeDir.exists()) {
                        homeDir.mkdirs();
                    }

                    List<String> prootCmd = buildProotCommand(prootBin, prefixPath, projectRoot, homeDir);
                    Map<String, String> prootEnv = userlandManager.prepareProotEnvironment(env, resolvedProjectName);

                    String[] envArr = new String[prootEnv.size()];
                    int idx = 0;
                    for (Map.Entry<String, String> entry : prootEnv.entrySet()) {
                        envArr[idx++] = entry.getKey() + "=" + entry.getValue();
                    }

                    p = PtyTransport.Global.get().createSubprocess(
                            prootCmd.toArray(new String[0]),
                            currentDir.getAbsolutePath(),
                            envArr,
                            rows,
                            cols
                    );
                    if (p != null) {
                        userlandActive = true;
                    }
                } catch (Throwable t) {
                    p = null;
                    String reason = t.getMessage() != null && !t.getMessage().trim().isEmpty()
                            ? t.getMessage().trim() : t.getClass().getSimpleName();
                    emulator.appendOutput("\r\n[VCode Terminal] Desktop shell unavailable (" + reason
                            + "), falling back to system shell...\r\n");
                    notifyOutput();
                }
            }

            // Option B: Packaged/linker-routed userland shell or native system shell inside PTY
            List<String> hostCmdList = null;
            Map<String, String> hostEnv = null;
            if (p == null && !destroyRequested) {
                userlandActive = false;
                if (isUserland) {
                    File prefixDir = userlandManager.getPrefixDir();
                    if (!UserlandBootstrapManager.hasPermissionsStamp(prefixDir)) {
                        userlandManager.ensureExecutablePermissions();
                    }
                }
                hostCmdList = userlandManager.buildHostShellCommand(currentDir);
                hostEnv = userlandManager.buildExecutionEnvironment(env, hostCmdList);

                String[] envArr = new String[hostEnv.size()];
                int idx = 0;
                for (Map.Entry<String, String> entry : hostEnv.entrySet()) {
                    envArr[idx++] = entry.getKey() + "=" + entry.getValue();
                }

                p = PtyTransport.Global.get().createSubprocess(
                        hostCmdList.toArray(new String[0]),
                        currentDir.getAbsolutePath(),
                        envArr,
                        rows,
                        cols
                );
            }

            if (destroyRequested) {
                if (p != null) {
                    try { p.destroy(); } catch (Exception ignored) {}
                }
                return;
            }

            if (p == null) {
                emulator.appendOutput("\r\n[VCode Terminal] PTY unavailable, starting basic shell...\r\n");
                notifyOutput();
                List<String> fallbackCmd = buildFallbackShellCommand(hostCmdList);
                ProcessBuilder shPb = new ProcessBuilder(fallbackCmd);
                shPb.directory(currentDir);
                shPb.redirectErrorStream(true);
                Map<String, String> fallbackEnv = hostEnv != null ? hostEnv : env;
                shPb.environment().clear();
                shPb.environment().putAll(fallbackEnv);
                fallbackProc = shPb.start();
            }

            final int currentGen;
            synchronized (this) {
                if (destroyRequested) {
                    if (p != null) {
                        try { p.destroy(); } catch (Exception ignored) {}
                    }
                    if (fallbackProc != null) {
                        try { fallbackProc.destroyForcibly(); } catch (Exception ignored) {}
                    }
                    return;
                }
                isUserlandSession = userlandActive;
                if (p != null) {
                    ptyProcess = p;
                    inputStream = ptyProcess.getInputStream();
                    outputStream = ptyProcess.getOutputStream();
                    // Re-apply latest viewport dimensions in case onSizeChanged fired while startup was in flight
                    int latestRows = initialRows >= 4 ? initialRows : 24;
                    int latestCols = initialCols >= 20 ? initialCols : 80;
                    if (latestRows != rows || latestCols != cols) {
                        ptyProcess.setWindowSize(latestRows, latestCols);
                    }
                } else {
                    fallbackProcess = fallbackProc;
                    inputStream = fallbackProc.getInputStream();
                    outputStream = fallbackProc.getOutputStream();
                }

                isRunning = true;
                currentGen = sessionGeneration.incrementAndGet();
            }

            // Start background stream reader thread on a dedicated daemon thread
            Thread readerThread = IdeScheduler.newDaemonThread(
                    "vcode-terminal-reader", () -> readProcessOutput(currentGen));
            readerThread.start();

            // Wait for exit on a dedicated daemon thread
            Thread exitThread = IdeScheduler.newDaemonThread(
                    "vcode-terminal-exit", () -> waitForExit(currentGen));
            exitThread.start();

            // Replay previous buffer if present (consume once so restart() doesn't replay stale history)
            String replayBuffer = initialBuffer;
            initialBuffer = null;
            if (replayBuffer != null && !replayBuffer.trim().isEmpty()) {
                emulator.appendOutput(replayBuffer);
                if (!replayBuffer.endsWith("\n") && !replayBuffer.endsWith("\r")) {
                    emulator.appendOutput("\r\n");
                }
            }

            notifySessionStarted(true);
            notifyOutput();
        } catch (Exception e) {
            isRunning = false;
            emulator.appendOutput("\r\n\033[31mFailed to start terminal: " + e.getMessage() + "\033[0m\r\n");
            notifySessionStarted(false);
            notifyOutput();
        }
    }

    private void readProcessOutput(int expectedGen) {
        InputStream is = inputStream;
        if (is == null) return;
        readProcessOutputFromStream(is, expectedGen);
    }

    void readTestStream(@NonNull InputStream is) {
        isRunning = true;
        int gen = sessionGeneration.incrementAndGet();
        readProcessOutputFromStream(is, gen);
    }

    /**
     * Reads raw PTY bytes and maintains UTF-8 code-point boundaries across arbitrary read chunks,
     * holding incomplete trailing multi-byte sequences in carryOverStream until completed.
     */
    void readProcessOutputFromStream(@NonNull InputStream is, int expectedGen) {
        ByteArrayOutputStream carryOverStream = new ByteArrayOutputStream();
        CharsetDecoder utf8Decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        byte[] buffer = new byte[4096];

        try {
            int bytesRead;
            while (isRunning && sessionGeneration.get() == expectedGen
                    && (bytesRead = is.read(buffer)) != -1) {
                if (!isRunning || sessionGeneration.get() != expectedGen) {
                    break;
                }
                if (bytesRead == 0) {
                    continue;
                }
                String chunk = decodeUtf8Chunk(buffer, bytesRead, carryOverStream, utf8Decoder);
                chunk = filterLinkerWarning(chunk);
                if (!chunk.isEmpty()) {
                    boolean appended = false;
                    synchronized (this) {
                        // Re-check generation under lock so dying PTY bytes from destroy() never leak into a restarted session
                        if (!isRunning || sessionGeneration.get() != expectedGen) {
                            break;
                        }
                        emulator.appendOutput(chunk);
                        appended = true;
                    }
                    if (appended) {
                        notifyOutput();
                    }
                }
            }

            if (isRunning && sessionGeneration.get() == expectedGen && carryOverStream.size() > 0) {
                String tail = filterLinkerWarning(flushUtf8CarryOver(carryOverStream, utf8Decoder));
                if (!tail.isEmpty()) {
                    boolean appended = false;
                    synchronized (this) {
                        if (isRunning && sessionGeneration.get() == expectedGen) {
                            emulator.appendOutput(tail);
                            appended = true;
                        }
                    }
                    if (appended) {
                        notifyOutput();
                    }
                }
            }
        } catch (Exception e) {
            if (sessionGeneration.get() == expectedGen && !destroyRequested && !isExpectedPtyEof(e)) {
                String msg = e.getMessage() != null && !e.getMessage().trim().isEmpty()
                        ? e.getMessage().trim() : e.getClass().getSimpleName();
                synchronized (this) {
                    if (sessionGeneration.get() == expectedGen && !destroyRequested) {
                        emulator.appendOutput("\r\n[VCode Terminal] Stream error: " + msg + "\r\n");
                    }
                }
                notifyOutput();
                notifyProcessTerminatedOnce(expectedGen, -1);
            }
        } finally {
            if (sessionGeneration.get() == expectedGen) {
                isRunning = false;
                notifyOutput();
            }
        }
    }

    /**
     * Linux reports PTY slave close (normal exit or crash) as EIO on the master fd.
     * Treat it as EOF so waitForExit() reports the child's actual exit code without racing.
     */
    static boolean isExpectedPtyEof(@Nullable Throwable error) {
        if (error == null) {
            return false;
        }
        String msg = error.getMessage();
        return msg != null && msg.contains("read failed: EIO");
    }

    @NonNull
    static String decodeUtf8Chunk(@NonNull byte[] buffer,
                                  int bytesRead,
                                  @NonNull ByteArrayOutputStream carryOverStream,
                                  @NonNull CharsetDecoder decoder) {
        if (bytesRead <= 0) {
            return "";
        }
        int clampedRead = Math.min(bytesRead, buffer.length);

        final byte[] combined;
        final int totalLen;
        if (carryOverStream.size() > 0) {
            carryOverStream.write(buffer, 0, clampedRead);
            combined = carryOverStream.toByteArray();
            totalLen = combined.length;
        } else {
            combined = buffer;
            totalLen = clampedRead;
        }
        // Always reset carry-over before writing newly detected incomplete tail bytes
        carryOverStream.reset();

        int completeLen = findCompleteUtf8Length(combined, totalLen);
        if (completeLen == 0 && totalLen >= 4) {
            // Force flush malformed sequences >= 4 bytes so the decoder replaces them rather
            // than letting invalid bytes accumulate in the carry-over stream indefinitely
            completeLen = totalLen;
        }
        if (completeLen < totalLen) {
            carryOverStream.write(combined, completeLen, totalLen - completeLen);
        }
        if (completeLen <= 0) {
            return "";
        }

        try {
            decoder.reset();
            CharBuffer decoded = decoder.decode(ByteBuffer.wrap(combined, 0, completeLen));
            return decoded.toString();
        } catch (CharacterCodingException e) {
            return new String(combined, 0, completeLen, StandardCharsets.UTF_8);
        }
    }

    @NonNull
    static String flushUtf8CarryOver(@NonNull ByteArrayOutputStream carryOverStream,
                                     @NonNull CharsetDecoder decoder) {
        if (carryOverStream.size() == 0) {
            return "";
        }
        byte[] remaining = carryOverStream.toByteArray();
        carryOverStream.reset();
        try {
            decoder.reset();
            CharBuffer decoded = decoder.decode(ByteBuffer.wrap(remaining));
            return decoded.toString();
        } catch (CharacterCodingException e) {
            return new String(remaining, StandardCharsets.UTF_8);
        }
    }

    /**
     * Scans the tail of a UTF-8 byte buffer using high-bit continuation masks (0x80) to find
     * the byte index immediately after the last complete UTF-8 character or invalid byte sequence.
     */
    static int findCompleteUtf8Length(@NonNull byte[] bytes, int length) {
        if (length <= 0) {
            return 0;
        }
        int last = bytes[length - 1] & 0xFF;
        if ((last & 0x80) == 0) {
            return length;
        }

        int idx = length - 1;
        int continuationCount = 0;
        while (idx >= 0 && (bytes[idx] & 0xC0) == 0x80 && continuationCount < 3) {
            continuationCount++;
            idx--;
        }

        if (idx < 0) {
            return length;
        }

        int lead = bytes[idx] & 0xFF;
        if ((lead & 0x80) == 0 || (lead & 0xC0) == 0x80) {
            return length;
        }

        final int expectedLen;
        if (lead >= 0xC2 && lead <= 0xDF) {
            expectedLen = 2;
        } else if (lead >= 0xE0 && lead <= 0xEF) {
            expectedLen = 3;
        } else if (lead >= 0xF0 && lead <= 0xF4) {
            expectedLen = 4;
        } else {
            return length;
        }

        int available = length - idx;
        return available < expectedLen ? idx : length;
    }

    static String filterLinkerWarning(String text) {
        if (text == null || text.isEmpty()) return "";
        if (text.contains("failed to find generated linker configuration")) {
            text = text.replace("WARNING: linker: Warning: failed to find generated linker configuration from \"/linkerconfig/ld.config.txt\"\r\n", "")
                       .replace("WARNING: linker: Warning: failed to find generated linker configuration from \"/linkerconfig/ld.config.txt\"\n", "")
                       .replace("WARNING: linker: Warning: failed to find generated linker configuration from \"/linkerconfig/ld.config.txt\"", "");
        }
        if (text.contains("unused DT entry: unknown processor-specific")) {
            String[] lines = text.split("(?<=\\n)");
            StringBuilder out = new StringBuilder(text.length());
            for (String line : lines) {
                if (line.contains("WARNING: linker:")
                        && line.contains("unused DT entry: unknown processor-specific")) {
                    continue;
                }
                out.append(line);
            }
            text = out.toString();
        }
        return text;
    }

    private void notifyProcessTerminatedOnce(int expectedGen, int exitCode) {
        if (lastNotifiedExitGen.getAndSet(expectedGen) == expectedGen) {
            return;
        }
        IdeScheduler.getInstance().runOnUi(() -> {
            if (sessionGeneration.get() == expectedGen) {
                for (TerminalSessionListener l : listeners) {
                    l.onProcessTerminated(exitCode);
                }
            }
        });
    }

    private void waitForExit(int expectedGen) {
        try {
            int exitCode;
            if (ptyProcess != null) {
                exitCode = ptyProcess.waitFor();
            } else if (fallbackProcess != null) {
                exitCode = fallbackProcess.waitFor();
            } else {
                exitCode = 0;
            }
            if (sessionGeneration.get() == expectedGen) {
                isRunning = false;
                if (exitCode != 0 && !destroyRequested) {
                    synchronized (this) {
                        if (sessionGeneration.get() == expectedGen && !destroyRequested) {
                            emulator.appendOutput("\r\n[Process exited with code " + exitCode + "]\r\n");
                        }
                    }
                    notifyOutput();
                }
                notifyProcessTerminatedOnce(expectedGen, exitCode);
            }
        } catch (Exception ignored) {
        } finally {
            if (sessionGeneration.get() == expectedGen) {
                isRunning = false;
            }
        }
    }

    private void notifyOutput() {
        if (outputNotifyPending.compareAndSet(false, true)) {
            IdeScheduler.getInstance().runOnUi(() -> {
                outputNotifyPending.set(false);
                for (TerminalSessionListener l : listeners) {
                    l.onOutput();
                }
            });
        }
    }

    private void notifySessionStarted(boolean running) {
        IdeScheduler.getInstance().runOnUi(() -> {
            for (TerminalSessionListener l : listeners) {
                l.onSessionStarted(running);
            }
        });
    }

    /**
     * Handles keyboard text input, streaming bytes directly down the PTY.
     */
    public synchronized void handleInput(@NonNull String text) {
        if (!isRunning) return;

        if (isCtrlActive && text.length() > 0) {
            char c = text.charAt(0);
            byte[] ctrlBytes = null;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '@' || (c >= '[' && c <= '_')) {
                byte b = (byte) (Character.toUpperCase(c) - '@');
                ctrlBytes = new byte[]{ b };
            }
            isCtrlActive = false;
            if (modifierResetListener != null) {
                IdeScheduler.getInstance().runOnUi(modifierResetListener);
            }
            if (ctrlBytes != null) {
                if (ctrlBytes[0] == 0x03) {
                    sendSpecialKey(SPECIAL_KEY_CTRL_C);
                } else if (ctrlBytes[0] == 0x04) {
                    sendSpecialKey(SPECIAL_KEY_CTRL_D);
                } else if (ctrlBytes[0] == 0x1A) {
                    sendSpecialKey(SPECIAL_KEY_CTRL_Z);
                } else if (ctrlBytes[0] == 0x0C) {
                    sendSpecialKey(SPECIAL_KEY_CTRL_L);
                } else {
                    writeBytesToProcess(ctrlBytes);
                }
                if (text.length() > 1) {
                    handleInput(text.substring(1));
                }
                return;
            }
        }

        if (isAltActive && text.length() > 0) {
            char c = text.charAt(0);
            isAltActive = false;
            if (modifierResetListener != null) {
                IdeScheduler.getInstance().runOnUi(modifierResetListener);
            }
            writeToProcess("\033" + c);
            if (text.length() > 1) {
                handleInput(text.substring(1));
            }
            return;
        }

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r' || c == '\n') {
                String line = currentInput.toString().trim();
                currentInput.setLength(0);
                inputCursorPos = 0;
                lastExecutedCommand = null;
                if (!UserlandBootstrapManager.getInstance().isInstalled()) {
                    if (line.startsWith("pkg ") || line.equals("pkg") || line.equals("pkg bootstrap") || isUserlandCommand(line)) {
                        showUserlandSettingsRedirection();
                        return;
                    }
                }
                if (!line.isEmpty()) {
                    TerminalSecurityPolicy.ValidationResult securityResult =
                            TerminalSecurityPolicy.validateCommand(line, projectRoot, currentDir, isUserlandSession);
                    if (!securityResult.isAllowed()) {
                        emulator.appendOutput("\r\n" + securityResult.getErrorMessage() + "\r\n");
                        notifyOutput();
                        notifyCommandExecuted(line);
                        return;
                    }
                    if (UserlandBootstrapManager.getInstance().isInstalled()) {
                        if (line.equals("pkg help") || line.equals("pkg --help") || line.equals("pkg -h") || line.equals("pkg")) {
                            emulator.appendOutput("\r\nVCode Desktop Package Manager (pkg)\r\n" +
                                    "Usage: pkg [command] [options]\r\n\r\n" +
                                    "Commands:\r\n" +
                                    "  pkg install <package>    Install a package (e.g. python, git, nodejs)\r\n" +
                                    "  pkg uninstall <package>  Uninstall a package\r\n" +
                                    "  pkg list                 List installed packages\r\n" +
                                    "  pkg search <query>       Search available packages\r\n" +
                                    "  pkg update               Update package index\r\n" +
                                    "  pkg upgrade              Upgrade installed packages\r\n" +
                                    "  pkg bootstrap            Install full rootless Linux environment\r\n\r\n");
                            notifyOutput();
                            notifyCommandExecuted(line);
                            return;
                        } else if (line.startsWith("pkg install ")) {
                            String pkgName = line.substring("pkg install ".length()).trim();
                            UserlandPackageManager.getInstance().installPackage(
                                    pkgName, new UserlandPackageManager.PackageOperationCallback() {
                                        @Override
                                        public void onSuccess(@NonNull String message) {
                                            emulator.appendOutput("\r\nPackage '" + pkgName + "' installed successfully.\r\n");
                                            notifyOutput();
                                        }

                                        @Override
                                        public void onError(@NonNull String error) {
                                            emulator.appendOutput("\r\n" + error + "\r\n");
                                            notifyOutput();
                                        }
                                    });
                            notifyCommandExecuted(line);
                            return;
                        } else if (line.equals("pkg list")) {
                            List<String> pkgs =
                                    UserlandPackageManager.getInstance().listInstalledPackages();
                            StringBuilder sb = new StringBuilder("\r\nInstalled packages:\r\n");
                            for (String p : pkgs) {
                                sb.append("  ").append(p).append("\r\n");
                            }
                            emulator.appendOutput(sb.toString());
                            notifyOutput();
                            notifyCommandExecuted(line);
                            return;
                        }
                    }
                }
            } else if (c == '\b' || c == 127) {
                if (inputCursorPos > 0 && currentInput.length() > 0) {
                    int deleteIndex = Math.min(inputCursorPos - 1, currentInput.length() - 1);
                    currentInput.deleteCharAt(deleteIndex);
                    inputCursorPos = Math.max(0, inputCursorPos - 1);
                }
            } else if (c >= 32) {
                if (inputCursorPos >= currentInput.length()) {
                    currentInput.append(c);
                } else {
                    currentInput.insert(inputCursorPos, c);
                }
                inputCursorPos++;
            }
        }

        if (ptyProcess == null && lastExecutedCommand != null) {
            emulator.appendOutput(text);
            notifyOutput();
        }

        writeToProcess(text);
    }

    public synchronized void write(@NonNull String text) {
        handleInput(text);
    }

    private synchronized void writeToProcess(String text) {
        if (!isRunning || outputStream == null || text == null) return;
        try {
            outputStream.write(text.getBytes(StandardCharsets.UTF_8));
            outputStream.flush();
        } catch (Exception e) {
            destroy();
        }
    }

    private synchronized void writeBytesToProcess(byte[] bytes) {
        if (!isRunning || outputStream == null || bytes == null) return;
        try {
            outputStream.write(bytes);
            outputStream.flush();
        } catch (Exception e) {
            destroy();
        }
    }

    /**
     * Dispatches standard VT100 / POSIX escape sequences and signals to the terminal.
     */
    public synchronized void sendSpecialKey(int specialKey) {
        if (!isRunning || outputStream == null) return;

        try {
            switch (specialKey) {
                case SPECIAL_KEY_ENTER:
                    String enterLine = currentInput.toString().trim();
                    currentInput.setLength(0);
                    inputCursorPos = 0;
                    lastExecutedCommand = null;
                    if (!UserlandBootstrapManager.getInstance().isInstalled()) {
                        if (enterLine.startsWith("pkg ") || enterLine.equals("pkg") || enterLine.equals("pkg bootstrap") || isUserlandCommand(enterLine)) {
                            showUserlandSettingsRedirection();
                            outputStream.write("\r".getBytes(StandardCharsets.UTF_8));
                            outputStream.flush();
                        } else {
                            outputStream.write("\r".getBytes(StandardCharsets.UTF_8));
                            outputStream.flush();
                        }
                    } else {
                        outputStream.write("\r".getBytes(StandardCharsets.UTF_8));
                        outputStream.flush();
                    }
                    break;
                case SPECIAL_KEY_BACKSPACE:
                    if (inputCursorPos > 0 && currentInput.length() > 0) {
                        int deleteIndex = Math.min(inputCursorPos - 1, currentInput.length() - 1);
                        currentInput.deleteCharAt(deleteIndex);
                        inputCursorPos = Math.max(0, inputCursorPos - 1);
                    }
                    outputStream.write(new byte[]{ 0x7F }); // ASCII 127 DEL
                    outputStream.flush();
                    break;
                case SPECIAL_KEY_ARROW_UP:
                    if (emulator != null) {
                        emulator.rewindWrappedContinuation();
                    }
                    currentInput.setLength(0);
                    inputCursorPos = 0;
                    outputStream.write("\033[A".getBytes(StandardCharsets.UTF_8));
                    outputStream.flush();
                    break;
                case SPECIAL_KEY_ARROW_DOWN:
                    if (emulator != null) {
                        emulator.rewindWrappedContinuation();
                    }
                    currentInput.setLength(0);
                    inputCursorPos = 0;
                    outputStream.write("\033[B".getBytes(StandardCharsets.UTF_8));
                    outputStream.flush();
                    break;
                case SPECIAL_KEY_ARROW_LEFT:
                    if (inputCursorPos > 0) {
                        inputCursorPos--;
                    }
                    outputStream.write("\033[D".getBytes(StandardCharsets.UTF_8));
                    outputStream.flush();
                    break;
                case SPECIAL_KEY_ARROW_RIGHT:
                    if (inputCursorPos < currentInput.length()) {
                        inputCursorPos++;
                    }
                    outputStream.write("\033[C".getBytes(StandardCharsets.UTF_8));
                    outputStream.flush();
                    break;
                case SPECIAL_KEY_HOME:
                    inputCursorPos = 0;
                    outputStream.write("\033[H".getBytes(StandardCharsets.UTF_8));
                    outputStream.flush();
                    break;
                case SPECIAL_KEY_END:
                    inputCursorPos = currentInput.length();
                    outputStream.write("\033[F".getBytes(StandardCharsets.UTF_8));
                    outputStream.flush();
                    break;
                case SPECIAL_KEY_DELETE:
                    if (inputCursorPos < currentInput.length()) {
                        currentInput.deleteCharAt(inputCursorPos);
                    }
                    outputStream.write("\033[3~".getBytes(StandardCharsets.UTF_8));
                    outputStream.flush();
                    break;
                case SPECIAL_KEY_CTRL_C:
                    currentInput.setLength(0);
                    inputCursorPos = 0;
                    lastExecutedCommand = null;
                    try {
                        outputStream.write(new byte[]{ 0x03 });
                        outputStream.flush();
                    } catch (Exception writeErr) {
                        if (ptyProcess != null) {
                            ptyProcess.sendSignal(2); // SIGINT fallback
                        }
                        throw writeErr;
                    }
                    break;
                case SPECIAL_KEY_CTRL_D:
                    outputStream.write(new byte[]{ 0x04 });
                    outputStream.flush();
                    break;
                case SPECIAL_KEY_CTRL_Z:
                    currentInput.setLength(0);
                    inputCursorPos = 0;
                    lastExecutedCommand = null;
                    try {
                        outputStream.write(new byte[]{ 0x1A });
                        outputStream.flush();
                    } catch (Exception writeErr) {
                        if (ptyProcess != null) {
                            ptyProcess.sendSignal(20); // SIGTSTP fallback
                        }
                        throw writeErr;
                    }
                    break;
                case SPECIAL_KEY_CTRL_L:
                    currentInput.setLength(0);
                    inputCursorPos = 0;
                    clearScreen();
                    break;
                case SPECIAL_KEY_TAB:
                    outputStream.write("\t".getBytes(StandardCharsets.UTF_8));
                    outputStream.flush();
                    break;
                case SPECIAL_KEY_ESC:
                    outputStream.write("\033".getBytes(StandardCharsets.UTF_8));
                    outputStream.flush();
                    break;
            }
        } catch (Exception e) {
            destroy();
        }
    }

    public synchronized void executeCommand(@NonNull String cmd) {
        if (cmd.isEmpty()) {
            writeToProcess("\r");
            return;
        }

        // Validate command security
        TerminalSecurityPolicy.ValidationResult securityResult =
                TerminalSecurityPolicy.validateCommand(cmd, projectRoot, currentDir, isUserlandSession);
        if (!securityResult.isAllowed()) {
            emulator.appendOutput(securityResult.getErrorMessage() + "\r\n");
            notifyOutput();
            notifyCommandExecuted(cmd);
            return;
        }

        if (cmd.equals("clear")) {
            clearScreen();
            return;
        }

        if (cmd.equals("exit")) {
            destroy();
            emulator.appendOutput("[Session terminated]\r\n");
            notifyOutput();
            return;
        }

        if (cmd.equals("pkg bootstrap") || cmd.startsWith("pkg bootstrap ")) {
            if (UserlandBootstrapManager.getInstance().isInstalled()) {
                emulator.appendOutput("Linux terminal environment is already installed and active.\r\n");
                notifyOutput();
                notifyCommandFinished(cmd, 0);
                return;
            }
            showUserlandSettingsRedirection();
            notifyCommandFinished(cmd, 1);
            return;
        }

        if (!UserlandBootstrapManager.getInstance().isInstalled()) {
            if (cmd.startsWith("pkg ") || cmd.equals("pkg") || isUserlandCommand(cmd)) {
                showUserlandSettingsRedirection();
                notifyCommandFinished(cmd, 1);
                return;
            }
        }

        if (cmd.startsWith("cd ") || cmd.equals("cd")) {
            if (handleCd(cmd)) {
                writeToProcess(cmd + "\r");
            }
            return;
        }

        if (history.isEmpty() || !history.get(history.size() - 1).equals(cmd)) {
            history.add(cmd);
            while (history.size() > MAX_HISTORY_SIZE) {
                history.remove(0);
            }
        }
        historyIndex = history.size();
        lastExecutedCommand = cmd;
        notifyCommandExecuted(cmd);

        writeToProcess(cmd + "\r");
    }

    private boolean handleCd(String cmd) {
        String target = cmd.length() > 2 ? cmd.substring(2).trim() : "";
        File newDir;
        if (target.isEmpty() || target.equals("~")) {
            newDir = projectRoot;
        } else if (target.startsWith("/")) {
            newDir = new File(target);
        } else {
            newDir = new File(currentDir, target);
        }

        try {
            newDir = newDir.getCanonicalFile();
        } catch (Exception e) {
            newDir = newDir.getAbsoluteFile();
        }

        if (projectRoot != null && !TerminalSecurityPolicy.isWithinScope(newDir, projectRoot)) {
            emulator.appendOutput("cd: permission denied: directory navigation is restricted to project workspace\r\n");
            notifyOutput();
            return false;
        }

        if (newDir.exists() && newDir.isDirectory()) {
            currentDir = newDir;
        }
        notifyCommandExecuted("cd");
        return true;
    }

    public synchronized void clearScreen() {
        emulator.clear();
        currentInput.setLength(0);
        inputCursorPos = 0;
        if (isRunning && outputStream != null) {
            try {
                outputStream.write(new byte[]{ 0x0C }); // POSIX Form Feed (Ctrl+L / 0x0C): instructs shell readline to clear screen & reprint prompt
                outputStream.flush();
            } catch (Exception ignored) {
            }
        }
        notifyOutput();
        notifyCommandExecuted("clear");
    }

    private void notifyCommandExecuted(@NonNull String command) {
        IdeScheduler.getInstance().runOnUi(() -> {
            for (TerminalSessionListener l : listeners) {
                l.onCommandExecuted(command);
            }
        });
    }

    private void notifyCommandFinished(@Nullable String command, int exitCode) {
        IdeScheduler.getInstance().runOnUi(() -> {
            for (TerminalSessionListener l : listeners) {
                l.onCommandFinished(command, exitCode);
            }
        });
    }

    public synchronized void restart() {
        restart(true);
    }

    public synchronized void restart(boolean clearScreen) {
        if (emulator != null) {
            if (emulator.getColumns() > 0) {
                this.initialCols = emulator.getColumns();
            }
            if (emulator.getRows() > 0) {
                this.initialRows = emulator.getRows();
            }
        }
        destroy();
        currentInput.setLength(0);
        inputCursorPos = 0;
        lastExecutedCommand = null;
        isCtrlActive = false;
        isAltActive = false;
        historyIndex = history.size();
        if (clearScreen) {
            initialBuffer = null;
            emulator.clear();
        }
        startAsync();
    }

    public void destroy() {
        final PtySessionProcess ptyToDestroy;
        final Process fallbackToDestroy;
        final InputStream inToClose;
        final OutputStream outToClose;
        synchronized (this) {
            destroyRequested = true;
            sessionGeneration.incrementAndGet();
            isRunning = false;
            ptyToDestroy = ptyProcess;
            ptyProcess = null;
            fallbackToDestroy = fallbackProcess;
            fallbackProcess = null;
            inToClose = inputStream;
            inputStream = null;
            outToClose = outputStream;
            outputStream = null;
        }
        if (ptyToDestroy == null && fallbackToDestroy == null && inToClose == null && outToClose == null) {
            return;
        }
        IdeScheduler.getInstance().runOnIo(() -> {
            try {
                if (ptyToDestroy != null) {
                    ptyToDestroy.destroy();
                }
            } catch (Exception ignored) {
            }
            try {
                if (fallbackToDestroy != null) {
                    fallbackToDestroy.destroy();
                    fallbackToDestroy.destroyForcibly();
                }
            } catch (Exception ignored) {
            }
            try {
                if (inToClose != null) {
                    inToClose.close();
                }
            } catch (Exception ignored) {
            }
            try {
                if (outToClose != null) {
                    outToClose.close();
                }
            } catch (Exception ignored) {
            }
        });
    }

    private boolean isUserlandCommand(@NonNull String cmd) {
        if (cmd.trim().isEmpty()) return false;
        String firstWord = cmd.trim().split("\\s+")[0].toLowerCase(java.util.Locale.US);
        return firstWord.equals("pkg") ||
                firstWord.equals("python") ||
                firstWord.equals("python3") ||
                firstWord.equals("pip") ||
                firstWord.equals("pip3") ||
                firstWord.equals("git") ||
                firstWord.equals("node") ||
                firstWord.equals("nodejs") ||
                firstWord.equals("npm") ||
                firstWord.equals("npx") ||
                firstWord.equals("curl") ||
                firstWord.equals("wget") ||
                firstWord.equals("gcc") ||
                firstWord.equals("g++") ||
                firstWord.equals("clang") ||
                firstWord.equals("make") ||
                firstWord.equals("bash") ||
                firstWord.equals("setup-userland");
    }

    private void showUserlandSettingsRedirection() {
        emulator.appendOutput("\r\n\033[01;33mLinux Environment is not installed.\033[00m\r\n" +
                "To enable packages, runtimes, and the desktop shell,\r\n" +
                "go to \033[01;36mSettings > Editor > Linux Environment\033[00m.\r\n\r\n");
        notifyOutput();
    }

    static List<String> buildProotCommand(@NonNull File prootBin,
                                          @NonNull String prefixPath,
                                          @NonNull File projectRoot,
                                          @NonNull File homeDir) {
        return UserlandBootstrapManager.buildProotCommand(
                prootBin, prefixPath, projectRoot, homeDir, "/workspace", Collections.emptyList());
    }
}
