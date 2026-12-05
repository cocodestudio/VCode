package com.cocode.vcode.ide.core.terminal;

import android.content.Context;
import android.os.Build;

import com.cocode.vcode.ide.core.platform.DeviceEnvironmentPort;
import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.terminal.userland.UserlandBootstrapManager;
import com.cocode.vcode.ide.core.terminal.userland.UserlandTarExtractor;
import com.cocode.vcode.ide.platform.AndroidDeviceEnvironmentPort;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies Android 10+ SELinux W^X execution routing, ELF inspection, dynamic linker invocation,
 * PRoot environment boundaries, chmod 0755 enforcement, and guest rootfs symlink resolution.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class UserlandSelinuxExecutionTest {

    private static final int ET_EXEC = 2;
    private static final int ET_DYN = 3;

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private Context context;
    private UserlandBootstrapManager manager;
    private File projectRoot;
    private File nativeLibDir;
    private int originalSdkInt;
    private StoragePaths previousStoragePaths;
    private DeviceEnvironmentPort previousDeviceEnv;

    @Before
    public void setUp() throws IOException {
        originalSdkInt = Build.VERSION.SDK_INT;
        ReflectionHelpers.setStaticField(Build.VERSION.class, "SDK_INT", Build.VERSION_CODES.R);
        context = RuntimeEnvironment.getApplication();
        previousStoragePaths = StoragePaths.Global.get();
        previousDeviceEnv = DeviceEnvironmentPort.Global.get();
        StoragePaths.Global.set(StoragePaths.forRootDir(context.getFilesDir()));
        DeviceEnvironmentPort.Global.set(new AndroidDeviceEnvironmentPort(context));
        manager = UserlandBootstrapManager.getInstance();
        manager.uninstall(context);
        projectRoot = tempFolder.newFolder("SelinuxWorkspace");
        nativeLibDir = tempFolder.newFolder("nativeLibs");
        context.getApplicationInfo().nativeLibraryDir = nativeLibDir.getAbsolutePath();
    }

    @After
    public void tearDown() {
        manager.uninstall(context);
        StoragePaths.Global.set(previousStoragePaths);
        DeviceEnvironmentPort.Global.set(previousDeviceEnv);
        ReflectionHelpers.setStaticField(Build.VERSION.class, "SDK_INT", originalSdkInt);
    }

    @Test
    public void testElfHeaderInspectionAndSystemLinkerCompatibility() throws IOException {
        File bionic64 = tempFolder.newFile("bionic64");
        writeMinimalElf(bionic64, true, ET_DYN, "/system/bin/linker64");

        assertTrue(UserlandBootstrapManager.isElfBinary(bionic64));
        assertTrue(UserlandBootstrapManager.isValidElfExecutable(bionic64));
        assertEquals(UserlandBootstrapManager.ELF_CLASS_64, UserlandBootstrapManager.readElfClass(bionic64));
        assertEquals("/system/bin/linker64", UserlandBootstrapManager.readElfInterpreter(bionic64));
        assertTrue(UserlandBootstrapManager.canExecuteViaSystemLinker(bionic64));

        File bionic32 = tempFolder.newFile("bionic32");
        writeMinimalElf(bionic32, false, ET_EXEC, "/system/bin/linker");

        assertTrue(UserlandBootstrapManager.isValidElfExecutable(bionic32));
        assertEquals(UserlandBootstrapManager.ELF_CLASS_32, UserlandBootstrapManager.readElfClass(bionic32));
        assertEquals("/system/bin/linker", UserlandBootstrapManager.readElfInterpreter(bionic32));
        assertTrue(UserlandBootstrapManager.canExecuteViaSystemLinker(bionic32));

        File musl64 = tempFolder.newFile("musl64");
        writeMinimalElf(musl64, true, ET_DYN, "/lib/ld-musl-aarch64.so.1");

        assertTrue(UserlandBootstrapManager.isValidElfExecutable(musl64));
        assertEquals("/lib/ld-musl-aarch64.so.1", UserlandBootstrapManager.readElfInterpreter(musl64));
        assertFalse("Foreign musl ELF must route through PRoot rather than Bionic linker",
                UserlandBootstrapManager.canExecuteViaSystemLinker(musl64));

        File plainText = tempFolder.newFile("plain.sh");
        writeText(plainText, "#!/bin/sh\necho hi\n");
        assertFalse(UserlandBootstrapManager.isElfBinary(plainText));
        assertFalse(UserlandBootstrapManager.isValidElfExecutable(plainText));
        assertEquals(UserlandBootstrapManager.ELF_CLASS_NONE, UserlandBootstrapManager.readElfClass(plainText));
        assertNull(UserlandBootstrapManager.readElfInterpreter(plainText));
    }

    @Test
    public void testProotAvailabilityRequiresValidProotAndLoaderInNativeLibDirOnApi29Plus() throws IOException {
        File proot = new File(nativeLibDir, "libproot.so");
        writeMinimalElf(proot, true, ET_DYN, "/system/bin/linker64");

        // Missing libloader.so on API 30 would cause PRoot to extract a loader into filesDir -> W^X denial
        assertFalse("API 30 must require libloader.so alongside libproot.so",
                manager.isProotAvailable(context));

        File loader = new File(nativeLibDir, "libloader.so");
        writeMinimalElf(loader, true, ET_DYN, null);

        assertTrue("Valid libproot.so + libloader.so inside nativeLibraryDir must satisfy SELinux boundaries",
                manager.isProotAvailable(context));

        Map<String, String> env = manager.prepareProotEnvironment(context, null, "TestApp");
        assertEquals(loader.getAbsolutePath(), env.get("PROOT_LOADER"));
        assertFalse("64-bit libloader.so must not be placed into PROOT_LOADER_32",
                env.containsKey("PROOT_LOADER_32"));
    }

    @Test
    public void testUnpackedUserlandBinariesRouteThroughSystemLinkerOnApi29Plus() throws IOException {
        manager.initializeMinimalEnvironment(context);
        File usrBin = new File(manager.getPrefixDir(context), "usr/bin");
        usrBin.mkdirs();

        // Install unpacked Bionic ELFs for sh, python3, and node inside filesDir/$PREFIX
        File shElf = new File(manager.getBinDir(context), "sh");
        UserlandTarExtractor.deleteOrUnlink(shElf);
        writeMinimalElf(shElf, true, ET_DYN, "/system/bin/linker64");

        File pythonElf = new File(usrBin, "python3");
        writeMinimalElf(pythonElf, true, ET_DYN, "/system/bin/linker64");

        File nodeElf = new File(usrBin, "node");
        writeMinimalElf(nodeElf, false, ET_EXEC, "/system/bin/linker");

        manager.ensureBaseEnvironment(context);

        List<String> shCmd = manager.buildExecutionCommand(context, "sh", Arrays.asList("-c", "echo ok"), projectRoot);
        assertEquals(Arrays.asList("/system/bin/linker64", shElf.getAbsolutePath(), "-c", "echo ok"), shCmd);
        assertTrue("argv[0] must be within system execution boundary",
                manager.isExecutionTargetAllowed(context, shCmd));

        List<String> pyCmd = manager.buildExecutionCommand(context, "python3", Arrays.asList("-V"), projectRoot);
        assertEquals(Arrays.asList("/system/bin/linker64", pythonElf.getAbsolutePath(), "-V"), pyCmd);
        assertTrue(manager.isExecutionTargetAllowed(context, pyCmd));

        List<String> nodeCmd = manager.buildExecutionCommand(context, "node", Arrays.asList("-v"), projectRoot);
        assertEquals(Arrays.asList("/system/bin/linker", nodeElf.getAbsolutePath(), "-v"), nodeCmd);
        assertTrue(manager.isExecutionTargetAllowed(context, nodeCmd));

        // Direct execution of files inside filesDir must be blocked on Android 10+ (API 29+)
        assertFalse("Direct execution inside filesDir must be rejected by SELinux boundary check",
                manager.isExecutionTargetAllowed(context, Collections.singletonList(shElf.getAbsolutePath())));
        assertFalse("Direct execution of Python in filesDir must be rejected on API 29+",
                manager.isExecutionTargetAllowed(context, Collections.singletonList(pythonElf.getAbsolutePath())));

        // Verify isBashAvailable recognizes ELF shell link via system linker on API 30
        assertTrue(manager.isBashAvailable(context));
    }

    @Test
    public void testPackagedBinariesInNativeLibDirRunWithinAppExecutionBoundary() throws IOException {
        File packagedPy = new File(nativeLibDir, "libpython3.so");
        File packagedNode = new File(nativeLibDir, "libnode.so");
        File packagedBash = new File(nativeLibDir, "libbash.so");
        writeMinimalElf(packagedPy, true, ET_DYN, "/system/bin/linker64");
        writeMinimalElf(packagedNode, true, ET_DYN, "/system/bin/linker64");
        writeMinimalElf(packagedBash, true, ET_DYN, "/system/bin/linker64");

        assertNotNull(manager.getPackagedBinary(context, "python3"));
        assertNotNull(manager.getPackagedBinary(context, "node"));
        assertNotNull(manager.getPackagedBinary(context, "bash"));
        assertTrue(manager.isBashAvailable(context));

        List<String> pyCmd = manager.buildExecutionCommand(context, "python3", Collections.singletonList("app.py"), projectRoot);
        assertEquals(Arrays.asList(packagedPy.getAbsolutePath(), "app.py"), pyCmd);
        assertTrue(manager.isWithinAppExecutionBoundary(context, new File(pyCmd.get(0))));
        assertTrue(manager.isExecutionTargetAllowed(context, pyCmd));

        List<String> nodeCmd = manager.buildExecutionCommand(context, "node", Collections.singletonList("index.js"), projectRoot);
        assertEquals(Arrays.asList(packagedNode.getAbsolutePath(), "index.js"), nodeCmd);
        assertTrue(manager.isExecutionTargetAllowed(context, nodeCmd));
    }

    @Test
    public void testGuestRootfsMuslBinariesRouteThroughValidProotEnvironment() throws IOException {
        manager.initializeMinimalEnvironment(context);

        File proot = new File(nativeLibDir, "libproot.so");
        File loader = new File(nativeLibDir, "libloader.so");
        writeMinimalElf(proot, true, ET_DYN, "/system/bin/linker64");
        writeMinimalElf(loader, true, ET_DYN, null);

        File prefixDir = manager.getPrefixDir(context);
        File busybox = new File(manager.getBinDir(context), "busybox");
        writeMinimalElf(busybox, true, ET_DYN, "/lib/ld-musl-aarch64.so.1");

        // Guest absolute symlink /bin/sh -> /bin/busybox (common in Alpine/Debian tarballs)
        File shFile = new File(manager.getBinDir(context), "sh");
        UserlandTarExtractor.createSymlink("/bin/busybox", shFile);

        File usrBin = new File(prefixDir, "usr/bin");
        usrBin.mkdirs();
        File pythonMusl = new File(usrBin, "python3");
        writeMinimalElf(pythonMusl, true, ET_DYN, "/lib/ld-musl-aarch64.so.1");
        File nodeMusl = new File(usrBin, "node");
        writeMinimalElf(nodeMusl, true, ET_DYN, "/lib/ld-musl-aarch64.so.1");

        // Ensure ensureBaseEnvironment preserves guest symlink /bin/sh -> /bin/busybox rather than overwriting it
        manager.ensureBaseEnvironment(context);
        assertTrue("sh -> /bin/busybox must resolve to guest ELF inside $PREFIX",
                UserlandBootstrapManager.isElfBinaryInPrefix(prefixDir, shFile));
        assertEquals(busybox.getCanonicalPath(),
                UserlandBootstrapManager.resolveGuestFile(prefixDir, shFile).getCanonicalPath());

        List<String> pyCmd = manager.buildExecutionCommand(context, "python3", Arrays.asList("-c", "print(1)"), projectRoot);
        assertEquals(proot.getAbsolutePath(), pyCmd.get(0));
        assertTrue(pyCmd.contains("--link2symlink"));
        assertTrue(pyCmd.contains("-r"));
        assertTrue(pyCmd.contains("/usr/bin/python3"));
        assertTrue(manager.isExecutionTargetAllowed(context, pyCmd));

        List<String> nodeCmd = manager.buildExecutionCommand(context, "node", Arrays.asList("server.js"), projectRoot);
        assertEquals(proot.getAbsolutePath(), nodeCmd.get(0));
        assertTrue(nodeCmd.contains("/usr/bin/node"));
        assertTrue(manager.isExecutionTargetAllowed(context, nodeCmd));
    }

    @Test
    public void testShebangScriptUnwrapsEnvAndNeverExecutesFilesDirDirectlyOnApi29Plus() throws IOException {
        manager.initializeMinimalEnvironment(context);

        File usrBin = new File(manager.getPrefixDir(context), "usr/bin");
        usrBin.mkdirs();
        File pythonElf = new File(usrBin, "python3");
        writeMinimalElf(pythonElf, true, ET_DYN, "/system/bin/linker64");

        // Pip script using "#!/usr/bin/env python3"
        File pipScript = new File(manager.getBinDir(context), "pip3");
        writeText(pipScript, "#!/usr/bin/env python3\nimport pip\n");

        List<String> pipCmd = manager.buildExecutionCommand(context, "pip3", Collections.singletonList("--version"), projectRoot);
        assertEquals("/system/bin/linker64", pipCmd.get(0));
        assertEquals(pythonElf.getAbsolutePath(), pipCmd.get(1));
        assertEquals(pipScript.getAbsolutePath(), pipCmd.get(2));
        assertEquals("--version", pipCmd.get(3));
        assertTrue("Wrapper script execution must never put filesDir script in argv[0]",
                manager.isExecutionTargetAllowed(context, pipCmd));
    }

    @Test
    public void testEnsureExecutablePermissionsSetsExecFlagsAcrossAllUserlandDirs() throws IOException {
        manager.initializeMinimalEnvironment(context);
        File prefix = manager.getPrefixDir(context);

        File sbinTool = new File(prefix, "sbin/apk");
        File usrBinTool = new File(prefix, "usr/bin/node");
        File libSo = new File(prefix, "usr/lib/libpython3.11.so.1.0");
        sbinTool.getParentFile().mkdirs();
        usrBinTool.getParentFile().mkdirs();
        libSo.getParentFile().mkdirs();

        writeMinimalElf(sbinTool, true, ET_DYN, null);
        writeMinimalElf(usrBinTool, true, ET_DYN, null);
        writeMinimalElf(libSo, true, ET_DYN, null);

        sbinTool.setExecutable(false, false);
        usrBinTool.setExecutable(false, false);
        libSo.setExecutable(false, false);

        manager.ensureExecutablePermissions(context);

        assertTrue("sbin binary must be executable", sbinTool.canExecute());
        assertTrue("usr/bin binary must be executable", usrBinTool.canExecute());
        assertTrue("usr/lib shared library must be executable", libSo.canExecute());
    }

    private static void writeText(File file, String text) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * Synthesizes a valid minimal little-endian ELF32/ELF64 binary with an optional PT_INTERP segment.
     */
    private static void writeMinimalElf(File file, boolean is64Bit, int eType, String interpreter) throws IOException {
        byte[] interpBytes = interpreter != null
                ? (interpreter + "\0").getBytes(StandardCharsets.UTF_8)
                : new byte[0];
        int ehdrSize = is64Bit ? 64 : 52;
        int phEntSize = is64Bit ? 56 : 32;
        int phNum = interpreter != null ? 1 : 0;
        int totalSize = ehdrSize + (phNum * phEntSize) + interpBytes.length;

        byte[] data = new byte[totalSize];
        // ELF magic + EI_CLASS + EI_DATA (little endian) + EI_VERSION
        data[0] = 0x7f;
        data[1] = 'E';
        data[2] = 'L';
        data[3] = 'F';
        data[4] = (byte) (is64Bit ? 2 : 1);
        data[5] = 1;
        data[6] = 1;

        writeLe16(data, 16, eType);
        writeLe16(data, 18, is64Bit ? 183 : 40); // EM_AARCH64 / EM_ARM
        writeLe32(data, 20, 1);

        if (is64Bit) {
            writeLe64(data, 32, phNum > 0 ? ehdrSize : 0); // e_phoff
            writeLe16(data, 52, ehdrSize);
            writeLe16(data, 54, phEntSize);
            writeLe16(data, 56, phNum);
        } else {
            writeLe32(data, 28, phNum > 0 ? ehdrSize : 0); // e_phoff
            writeLe16(data, 40, ehdrSize);
            writeLe16(data, 42, phEntSize);
            writeLe16(data, 44, phNum);
        }

        if (interpreter != null) {
            int phOff = ehdrSize;
            int interpOff = ehdrSize + phEntSize;
            if (is64Bit) {
                writeLe32(data, phOff, 3); // PT_INTERP
                writeLe32(data, phOff + 4, 4); // PF_R
                writeLe64(data, phOff + 8, interpOff);
                writeLe64(data, phOff + 32, interpBytes.length);
            } else {
                writeLe32(data, phOff, 3); // PT_INTERP
                writeLe32(data, phOff + 4, interpOff);
                writeLe32(data, phOff + 16, interpBytes.length);
                writeLe32(data, phOff + 24, 4); // PF_R
            }
            System.arraycopy(interpBytes, 0, data, interpOff, interpBytes.length);
        }

        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(data);
        }
    }

    private static void writeLe16(byte[] buf, int off, int val) {
        buf[off] = (byte) (val & 0xFF);
        buf[off + 1] = (byte) ((val >>> 8) & 0xFF);
    }

    private static void writeLe32(byte[] buf, int off, long val) {
        buf[off] = (byte) (val & 0xFF);
        buf[off + 1] = (byte) ((val >>> 8) & 0xFF);
        buf[off + 2] = (byte) ((val >>> 16) & 0xFF);
        buf[off + 3] = (byte) ((val >>> 24) & 0xFF);
    }

    private static void writeLe64(byte[] buf, int off, long val) {
        for (int i = 0; i < 8; i++) {
            buf[off + i] = (byte) ((val >>> (8 * i)) & 0xFF);
        }
    }
}
