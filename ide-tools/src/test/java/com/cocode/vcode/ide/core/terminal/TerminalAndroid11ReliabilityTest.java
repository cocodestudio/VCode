package com.cocode.vcode.ide.core.terminal;

import com.cocode.vcode.ide.core.platform.DeviceEnvironmentPort;
import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.core.terminal.userland.UserlandBootstrapManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM regression tests for Android 11 terminal environment hygiene,
 * linker warning filtering, fallback shell flags, and unexpected stream errors.
 */
public class TerminalAndroid11ReliabilityTest {

    private File tempRoot;
    private File fakeNativeLibDir;
    private StoragePaths prevStoragePaths;
    private DeviceEnvironmentPort prevDeviceEnv;

    @Before
    public void setUp() throws IOException {
        tempRoot = Files.createTempDirectory("vcode-term-a11-test").toFile();
        fakeNativeLibDir = new File(tempRoot, "nativeLib");
        fakeNativeLibDir.mkdirs();

        prevStoragePaths = StoragePaths.Global.get();
        prevDeviceEnv = DeviceEnvironmentPort.Global.get();

        StoragePaths.Global.set(StoragePaths.forRootDir(tempRoot));
        DeviceEnvironmentPort.Global.set(new DeviceEnvironmentPort() {
            @Override
            public int getSdkInt() {
                return 30;
            }

            @NonNull
            @Override
            public String[] getSupportedAbis() {
                return new String[]{"arm64-v8a"};
            }

            @Nullable
            @Override
            public String getNativeLibraryDir() {
                return fakeNativeLibDir.getAbsolutePath();
            }

            @Override
            public long getTotalRamMb() {
                return 4096L;
            }

            @Override
            public long getAvailableStorageMb(@Nullable File path) {
                return 4096L;
            }

            @Override
            public boolean isDarkTheme() {
                return true;
            }
        });
    }

    @After
    public void tearDown() {
        StoragePaths.Global.set(prevStoragePaths);
        DeviceEnvironmentPort.Global.set(prevDeviceEnv);
        deleteRecursively(tempRoot);
    }

    @Test
    public void testHostSystemShellOmitsLdLibraryPathAndLdPreload() {
        Map<String, String> base = new HashMap<>();
        base.put("LD_LIBRARY_PATH", "/dirty/path");
        base.put("LD_PRELOAD", "/dirty/preload.so");

        Map<String, String> env = UserlandBootstrapManager.getInstance()
                .buildExecutionEnvironment(base, Arrays.asList("/system/bin/sh", "-l"));

        assertNull("Plain /system/bin/sh must not inherit polluted LD_LIBRARY_PATH",
                env.get("LD_LIBRARY_PATH"));
        assertNull("LD_PRELOAD must be removed", env.get("LD_PRELOAD"));
        assertNotNull("PREFIX should remain set", env.get("PREFIX"));
    }

    @Test
    public void testUserlandBinaryExecutionEnvironmentUsesCleanLdLibraryPath() {
        Map<String, String> env = UserlandBootstrapManager.getInstance()
                .buildExecutionEnvironment(Collections.emptyMap(),
                        Collections.singletonList(new File(fakeNativeLibDir, "libproot.so").getAbsolutePath()));

        String ldPath = env.get("LD_LIBRARY_PATH");
        assertNotNull(ldPath);
        assertTrue(ldPath.contains(fakeNativeLibDir.getAbsolutePath()));
        assertFalse("Must not contain duplicate usr/usr/lib segment",
                ldPath.contains("usr" + File.separator + "usr" + File.separator + "lib"));
        assertNull(env.get("LD_PRELOAD"));
    }

    @Test
    public void testBaseEnvironmentPreservesSafeAndroidVarsAndBlocksJvmPollution() {
        Map<String, String> host = new HashMap<>();
        host.put("PATH", "/system/bin:/system/xbin");
        host.put("ANDROID_ROOT", "/system");
        host.put("ANDROID_DATA", "/data");
        host.put("ANDROID_STORAGE", "/storage");
        host.put("EXTERNAL_STORAGE", "/sdcard");
        host.put("TZ", "UTC");
        host.put("LD_PRELOAD", "/system/lib64/libsigchain.so");
        host.put("BOOTCLASSPATH", "/apex/com.android.art/javalib/core-oj.jar");
        host.put("DEX2OATBOOTCLASSPATH", "/system/framework/core.jar");
        host.put("SYSTEMSERVERCLASSPATH", "/system/framework/services.jar");
        host.put("LD_CONFIG_FILE", "/linkerconfig/ld.config.txt");
        host.put("ANDROID_ART_ROOT", "/apex/com.android.art");

        File hist = new File(tempRoot, "history");
        Map<String, String> clean = TerminalSession.buildBaseEnvironment(
                host, tempRoot, hist, "demo", new File(tempRoot, "usr").getAbsolutePath());

        assertEquals("/system", clean.get("ANDROID_ROOT"));
        assertEquals("/data", clean.get("ANDROID_DATA"));
        assertEquals("/storage", clean.get("ANDROID_STORAGE"));
        assertEquals("/sdcard", clean.get("EXTERNAL_STORAGE"));
        assertEquals("UTC", clean.get("TZ"));

        assertNull(clean.get("LD_PRELOAD"));
        assertNull(clean.get("BOOTCLASSPATH"));
        assertNull(clean.get("DEX2OATBOOTCLASSPATH"));
        assertNull(clean.get("SYSTEMSERVERCLASSPATH"));
        assertNull(clean.get("LD_CONFIG_FILE"));
        assertNull(clean.get("ANDROID_ART_ROOT"));
    }

    @Test
    public void testFallbackShellCommandUsesInteractiveFlag() throws IOException {
        File fakeSh = new File(tempRoot, "fake-sh");
        fakeSh.createNewFile();
        List<String> cmd = TerminalSession.buildFallbackShellCommand(
                Arrays.asList(fakeSh.getAbsolutePath(), "-l"));

        assertEquals(fakeSh.getAbsolutePath(), cmd.get(0));
        assertTrue("Fallback shell must pass -i for prompt generation without a PTY", cmd.contains("-i"));
        assertFalse("Fallback shell should replace bare -l with -i", cmd.contains("-l"));
    }

    @Test
    public void testFilterLinkerWarningStripsHarmlessWarningsAndKeepsRealErrors() {
        String webviewWarn = "WARNING: linker: Warning: \"/data/app/.../com.google.android.webview.../base.apk!/lib/arm64-v8a/libwebviewchromium.so\" unused DT entry: unknown processor-specific (type 0x70000001 arg 0x0) (ignoring)\r\n";
        String configWarn = "WARNING: linker: Warning: failed to find generated linker configuration from \"/linkerconfig/ld.config.txt\"\n";
        String realError = "CANNOT LINK EXECUTABLE \"/data/local/tmp/foo\": library \"libmissing.so\" not found\r\n";
        String combined = webviewWarn + configWarn + realError;

        String filtered = TerminalSession.filterLinkerWarning(combined);
        assertFalse(filtered.contains("unused DT entry: unknown processor-specific"));
        assertFalse(filtered.contains("failed to find generated linker configuration"));
        assertTrue(filtered.contains("CANNOT LINK EXECUTABLE"));
        assertTrue(filtered.contains("libmissing.so"));
    }

    @Test
    public void testReadProcessOutputSurfacesStreamErrorAndNotifiesTerminationOnce() {
        IdeScheduler prevScheduler = IdeScheduler.getInstance();
        IdeScheduler inlineScheduler = new IdeScheduler(
                com.cocode.vcode.ide.core.platform.IdeLogger.NO_OP,
                IdeScheduler.createInlineMainDispatcher());
        IdeScheduler.install(inlineScheduler);
        try {
            TerminalSession session = new TerminalSession(tempRoot, true);
            AtomicInteger terminatedCount = new AtomicInteger(0);
            AtomicInteger lastExitCode = new AtomicInteger(0);
            session.addListener(new TerminalSession.TerminalSessionListener() {
                @Override
                public void onOutput() {}

                @Override
                public void onProcessTerminated(int exitCode) {
                    terminatedCount.incrementAndGet();
                    lastExitCode.set(exitCode);
                }
            });

            InputStream failingStream = new InputStream() {
                @Override
                public int read() throws IOException {
                    throw new IOException("EBADF simulated");
                }

                @Override
                public int read(@NonNull byte[] b, int off, int len) throws IOException {
                    throw new IOException("EBADF simulated");
                }
            };

            session.readTestStream(failingStream);

            String text = session.getBuffer().getAllText();
            assertTrue("Stream error should be visible in terminal buffer, got: " + text,
                    text.contains("Stream error") && text.contains("EBADF simulated"));
            assertEquals(1, terminatedCount.get());
            assertEquals(-1, lastExitCode.get());
        } finally {
            IdeScheduler.install(prevScheduler);
        }
    }

    @Test
    public void testReadProcessOutputTreatsPtyEioAsCleanEof() {
        IdeScheduler prevScheduler = IdeScheduler.getInstance();
        IdeScheduler inlineScheduler = new IdeScheduler(
                com.cocode.vcode.ide.core.platform.IdeLogger.NO_OP,
                IdeScheduler.createInlineMainDispatcher());
        IdeScheduler.install(inlineScheduler);
        try {
            TerminalSession session = new TerminalSession(tempRoot, true);
            AtomicInteger terminatedCount = new AtomicInteger(0);
            session.addListener(new TerminalSession.TerminalSessionListener() {
                @Override
                public void onOutput() {}

                @Override
                public void onProcessTerminated(int exitCode) {
                    terminatedCount.incrementAndGet();
                }
            });

            InputStream eioStream = new InputStream() {
                @Override
                public int read() throws IOException {
                    throw new IOException("read failed: EIO (I/O error)");
                }

                @Override
                public int read(@NonNull byte[] b, int off, int len) throws IOException {
                    throw new IOException("read failed: EIO (I/O error)");
                }
            };

            session.readTestStream(eioStream);

            String text = session.getBuffer().getAllText();
            assertFalse("PTY master EIO hangup must not print a Stream error, got: " + text,
                    text.contains("Stream error"));
            assertEquals("waitForExit must own termination notification on PTY EIO",
                    0, terminatedCount.get());
        } finally {
            IdeScheduler.install(prevScheduler);
        }
    }

    private static void deleteRecursively(@Nullable File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        file.delete();
    }
}
