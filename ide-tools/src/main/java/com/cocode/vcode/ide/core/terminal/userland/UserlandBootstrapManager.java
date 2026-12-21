package com.cocode.vcode.ide.core.terminal.userland;

import com.cocode.vcode.ide.core.platform.DeviceEnvironmentPort;
import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Coordinates the rootless Linux userland subsystem, delegating download/checksum,
 * installation, PRoot command construction, and SELinux W^X routing to focused services.
 */
public final class UserlandBootstrapManager {

    public interface BootstrapCallback {
        void onProgress(int stage, int totalStages, @NonNull String stageName, int percent, @Nullable String detail);
        void onSuccess();
        void onError(@NonNull String error);
    }

    public static final String BOOTSTRAP_VERSION = "1.0.1";
    public static final String DEFAULT_BOOTSTRAP_URL_TEMPLATE =
            "https://github.com/cocodestudio/vcode-userland-bootstrap/releases/download/v%s/bootstrap-%s.tar.gz";

    public static final int ELF_CLASS_NONE = 0;
    public static final int ELF_CLASS_32 = 1;
    public static final int ELF_CLASS_64 = 2;
    public static final String PERMS_STAMP_FILE = ".vcode_perms_ok";

    private static volatile UserlandBootstrapManager instance;

    private final BootstrapDownloader downloader = new BootstrapDownloader();
    private final BootstrapInstaller installer = new BootstrapInstaller();
    private final ProotCommandBuilder prootBuilder = new ProotCommandBuilder();
    private final SelinuxExecutionGate executionGate = new SelinuxExecutionGate();

    public static synchronized UserlandBootstrapManager getInstance() {
        if (instance == null) {
            instance = new UserlandBootstrapManager();
        }
        return instance;
    }

    private UserlandBootstrapManager() {
    }

    @NonNull
    public static UserlandEnvironment environment() {
        StoragePaths paths = StoragePaths.Global.get();
        DeviceEnvironmentPort env = DeviceEnvironmentPort.Global.get();
        return new UserlandEnvironment(
                paths.filesDir(),
                paths.cacheDir(),
                env.getNativeLibraryDir(),
                env.getSdkInt(),
                env.getSupportedAbis());
    }

    @NonNull
    public static UserlandEnvironment environmentFromContext(@Nullable Object context) {
        return environment();
    }

    @NonNull public File getPrefixDir() { return environment().getPrefixDir(); }
    @NonNull public File getPrefixDir(@Nullable Object context) { return getPrefixDir(); }
    @NonNull public File getBinDir() { return environment().getBinDir(); }
    @NonNull public File getBinDir(@Nullable Object context) { return getBinDir(); }
    @NonNull public File getLibDir() { return environment().getLibDir(); }
    @NonNull public File getLibDir(@Nullable Object context) { return getLibDir(); }
    @NonNull public File getEtcDir() { return environment().getEtcDir(); }
    @NonNull public File getEtcDir(@Nullable Object context) { return getEtcDir(); }
    @NonNull public File getTmpDir() { return environment().getTmpDir(); }
    @NonNull public File getTmpDir(@Nullable Object context) { return getTmpDir(); }
    @NonNull public File getVarDir() { return environment().getVarDir(); }
    @NonNull public File getVarDir(@Nullable Object context) { return getVarDir(); }
    @NonNull public File getDpkgDir() { return environment().getDpkgDir(); }
    @NonNull public File getDpkgDir(@Nullable Object context) { return getDpkgDir(); }
    @NonNull public File getBashFile() { return environment().getBashFile(); }
    @NonNull public File getBashFile(@Nullable Object context) { return getBashFile(); }
    @NonNull public File getPkgFile() { return environment().getPkgFile(); }
    @NonNull public File getPkgFile(@Nullable Object context) { return getPkgFile(); }
    @NonNull public File getHomeDir() { return environment().getHomeDir(); }
    @NonNull public File getHomeDir(@Nullable Object context) { return getHomeDir(); }

    @NonNull public File getProotBinary() { return prootBuilder.getProotBinary(environment()); }
    @NonNull public File getProotBinary(@Nullable Object context) { return getProotBinary(); }
    @NonNull public File getProotLoader() { return prootBuilder.getProotLoader(environment()); }
    @NonNull public File getProotLoader(@Nullable Object context) { return getProotLoader(); }
    @Nullable public File getProotLoader32() { return prootBuilder.getProotLoader32(environment(), executionGate); }
    @Nullable public File getProotLoader32(@Nullable Object context) { return getProotLoader32(); }
    public boolean isProotAvailable() { return prootBuilder.isProotAvailable(environment(), executionGate); }
    public boolean isProotAvailable(@Nullable Object context) { return isProotAvailable(); }
    public boolean isInstalled() { return installer.isInstalled(environment()); }
    public boolean isInstalled(@Nullable Object context) { return isInstalled(); }
    public boolean isBashAvailable() { return executionGate.isBashAvailable(environment(), prootBuilder); }
    public boolean isBashAvailable(@Nullable Object context) { return isBashAvailable(); }

    @NonNull public String getNormalizedArch() { return downloader.getNormalizedArch(DeviceEnvironmentPort.Global.get().getSupportedAbis()); }
    @NonNull public String resolveDefaultDownloadUrl() { return downloader.resolveDefaultDownloadUrl(DeviceEnvironmentPort.Global.get().getSupportedAbis()); }
    @NonNull public String resolveDownloadUrl(@Nullable String customUrl) { return downloader.resolveDownloadUrl(customUrl, DeviceEnvironmentPort.Global.get().getSupportedAbis()); }
    @Nullable public String fetchExpectedSha256(@NonNull String archiveUrl) { return downloader.fetchExpectedSha256(archiveUrl); }
    public void cancelInstall() { downloader.cancelInstall(); }

    public boolean uninstallBootstrap() {
        return installer.uninstallBootstrap(environment(), downloader);
    }

    public boolean uninstallBootstrap(@Nullable Object context) {
        return uninstallBootstrap();
    }

    public void installBootstrap(@Nullable String customUrl,
                                 @Nullable BootstrapCallback callback) {
        downloader.installBootstrap(environment(), installer, customUrl, callback);
    }

    public void installBootstrap(@Nullable Object context,
                                 @Nullable String customUrl,
                                 @Nullable BootstrapCallback callback) {
        installBootstrap(customUrl, callback);
    }

    public void initializeMinimalEnvironment() throws IOException {
        installer.initializeMinimalEnvironment(environment(), executionGate);
    }

    public void initializeMinimalEnvironment(@Nullable Object context) throws IOException {
        initializeMinimalEnvironment();
    }

    public void ensureBaseEnvironment() throws IOException {
        installer.ensureBaseEnvironment(environment(), executionGate);
    }

    public void ensureBaseEnvironment(@Nullable Object context) throws IOException {
        ensureBaseEnvironment();
    }

    /**
     * Rewrites shell profile hooks so existing userland installs receive updated
     * prompt and workspace navigation wrappers without reinstalling the bootstrap.
     */
    public void refreshShellProfiles() {
        installer.refreshShellProfiles(environment());
    }

    public static boolean hasPermissionsStamp(@NonNull File prefixDir) {
        return getInstance().executionGate.hasPermissionsStamp(prefixDir);
    }

    public static void markPermissionsOk(@NonNull File prefixDir) {
        getInstance().executionGate.markPermissionsOk(prefixDir);
    }

    public static boolean invalidatePermissionsStamp(@NonNull File prefixDir) {
        return getInstance().executionGate.invalidatePermissionsStamp(prefixDir);
    }

    public static void ensureTargetExecutable(@NonNull File prefixDir, @Nullable File target) {
        getInstance().executionGate.ensureTargetExecutable(prefixDir, target);
    }

    public void ensureExecutablePermissions() {
        executionGate.ensureExecutablePermissions(environment());
    }

    public void ensureExecutablePermissions(@Nullable Object context) {
        ensureExecutablePermissions();
    }

    public static void ensureExecutablePermissions(@NonNull File prefixDir) {
        getInstance().executionGate.ensureExecutablePermissions(prefixDir);
    }

    public boolean uninstall() {
        return installer.uninstall(environment());
    }

    public boolean uninstall(@Nullable Object context) {
        return uninstall();
    }

    public static boolean isElfBinary(@Nullable File file) { return getInstance().executionGate.isElfBinary(file); }
    public static boolean isValidElfExecutable(@Nullable File file) { return getInstance().executionGate.isValidElfExecutable(file); }
    public static int readElfClass(@Nullable File file) { return getInstance().executionGate.readElfClass(file); }
    @Nullable public static String readElfInterpreter(@Nullable File file) { return getInstance().executionGate.readElfInterpreter(file); }
    public static boolean canExecuteViaSystemLinker(@Nullable File elfFile) { return getInstance().executionGate.canExecuteViaSystemLinker(elfFile); }

    @Nullable
    public static String resolveSystemDynamicLinkerPath(int elfClass, @Nullable String elfInterpreter) {
        return getInstance().executionGate.resolveSystemDynamicLinkerPath(elfClass, elfInterpreter);
    }

    @Nullable
    public static File resolveGuestFile(@NonNull File prefixDir, @NonNull File guestFile) {
        return getInstance().executionGate.resolveGuestFile(prefixDir, guestFile);
    }

    public static boolean isElfBinaryInPrefix(@NonNull File prefixDir, @Nullable File file) {
        return getInstance().executionGate.isElfBinaryInPrefix(prefixDir, file);
    }

    public boolean isWithinAppExecutionBoundary(@Nullable File executable) {
        return executionGate.isWithinAppExecutionBoundary(environment(), executable);
    }

    public boolean isWithinAppExecutionBoundary(@Nullable Object context, @Nullable File executable) {
        return isWithinAppExecutionBoundary(executable);
    }

    public boolean isExecutionTargetAllowed(@Nullable List<String> command) {
        return executionGate.isExecutionTargetAllowed(environment(), command);
    }

    public boolean isExecutionTargetAllowed(@Nullable Object context, @Nullable List<String> command) {
        return isExecutionTargetAllowed(command);
    }

    @Nullable
    public File getPackagedBinary(@NonNull String binaryName) {
        return executionGate.getPackagedBinary(environment(), binaryName);
    }

    @Nullable
    public File getPackagedBinary(@Nullable Object context, @NonNull String binaryName) {
        return getPackagedBinary(binaryName);
    }

    @Nullable
    public File resolveUserlandBinary(@NonNull String binaryNameOrPath) {
        return executionGate.resolveUserlandBinary(environment(), binaryNameOrPath);
    }

    @Nullable
    public File resolveUserlandBinary(@Nullable Object context, @NonNull String binaryNameOrPath) {
        return resolveUserlandBinary(binaryNameOrPath);
    }

    @NonNull
    public List<String> buildExecutionCommand(@NonNull String binaryNameOrPath,
                                              @Nullable List<String> args,
                                              @Nullable File workspaceDir) {
        return executionGate.buildExecutionCommand(
                environment(), prootBuilder, installer, binaryNameOrPath, args, workspaceDir);
    }

    @NonNull
    public List<String> buildExecutionCommand(@Nullable Object context,
                                              @NonNull String binaryNameOrPath,
                                              @Nullable List<String> args,
                                              @Nullable File workspaceDir) {
        return buildExecutionCommand(binaryNameOrPath, args, workspaceDir);
    }

    @NonNull
    public List<String> buildExecutionCommand(@Nullable Object context,
                                              @NonNull String binaryNameOrPath,
                                              @Nullable List<String> args) {
        return buildExecutionCommand(binaryNameOrPath, args, null);
    }

    @NonNull
    public List<String> buildHostShellCommand(@Nullable File workspaceDir) {
        return executionGate.buildHostShellCommand(
                environment(), prootBuilder, installer, workspaceDir);
    }

    @NonNull
    public List<String> buildHostShellCommand(@Nullable Object context, @Nullable File workspaceDir) {
        return buildHostShellCommand(workspaceDir);
    }

    @NonNull
    public static List<String> buildProotCommand(@NonNull File prootBin,
                                                 @NonNull String prefixPath,
                                                 @Nullable File projectRoot,
                                                 @NonNull File homeDir,
                                                 @Nullable String workingDirInGuest,
                                                 @NonNull List<String> guestCommand) {
        UserlandBootstrapManager mgr = getInstance();
        return mgr.prootBuilder.buildProotCommand(
                prootBin, prefixPath, projectRoot, homeDir, workingDirInGuest, guestCommand, mgr.executionGate);
    }

    @NonNull
    public Map<String, String> prepareProotEnvironment(@Nullable Map<String, String> baseEnv,
                                                       @Nullable String projectName) {
        return prootBuilder.prepareProotEnvironment(
                environment(), executionGate, baseEnv, projectName);
    }

    @NonNull
    public Map<String, String> prepareProotEnvironment(@Nullable Object context,
                                                       @Nullable Map<String, String> baseEnv,
                                                       @Nullable String projectName) {
        return prepareProotEnvironment(baseEnv, projectName);
    }

    @NonNull
    public Map<String, String> buildExecutionEnvironment(@Nullable Map<String, String> baseEnv) {
        return prootBuilder.buildExecutionEnvironment(environment(), baseEnv);
    }

    @NonNull
    public Map<String, String> buildExecutionEnvironment(@Nullable Map<String, String> baseEnv,
                                                         @Nullable List<String> command) {
        return prootBuilder.buildExecutionEnvironment(environment(), baseEnv, command);
    }

    @NonNull
    public Map<String, String> buildExecutionEnvironment(@Nullable Object context,
                                                         @Nullable Map<String, String> baseEnv) {
        return buildExecutionEnvironment(baseEnv);
    }

    @Nullable
    public static String readSymlinkOrFallbackTarget(@NonNull File file) {
        return getInstance().executionGate.readSymlinkOrFallbackTarget(file);
    }
}
