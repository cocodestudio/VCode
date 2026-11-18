package com.cocode.vcode.ide.core.terminal;

import com.cocode.vcode.ide.core.terminal.userland.UserlandBootstrapManager;
import com.cocode.vcode.ide.core.terminal.userland.UserlandTarExtractor;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Verifies that the .vcode_perms_ok stamp gates recursive directory permission scans
 * and that individual target binaries are made executable on-demand.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class UserlandPermissionsGateTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File prefixDir;
    private File binDir;

    @Before
    public void setUp() throws Exception {
        prefixDir = tempFolder.newFolder("usr");
        binDir = new File(prefixDir, "bin");
        binDir.mkdirs();
    }

    @Test
    public void testStampFileLifecycle() {
        assertFalse(UserlandBootstrapManager.hasPermissionsStamp(prefixDir));

        UserlandBootstrapManager.markPermissionsOk(prefixDir);
        assertTrue(UserlandBootstrapManager.hasPermissionsStamp(prefixDir));
        assertTrue(new File(prefixDir, UserlandBootstrapManager.PERMS_STAMP_FILE).exists());

        boolean invalidated = UserlandBootstrapManager.invalidatePermissionsStamp(prefixDir);
        assertTrue(invalidated);
        assertFalse(UserlandBootstrapManager.hasPermissionsStamp(prefixDir));
        assertFalse(new File(prefixDir, UserlandBootstrapManager.PERMS_STAMP_FILE).exists());
    }

    @Test
    public void testEnsureExecutablePermissionsWritesStamp() throws Exception {
        assertFalse(UserlandBootstrapManager.hasPermissionsStamp(prefixDir));

        File testBin = new File(binDir, "mytool");
        writeMinimalExecutable(testBin);

        UserlandBootstrapManager.ensureExecutablePermissions(prefixDir);

        assertTrue("Stamp must be written after ensureExecutablePermissions finishes",
                UserlandBootstrapManager.hasPermissionsStamp(prefixDir));
    }

    @Test
    public void testEnsureTargetExecutableMakesTargetExecutable() throws Exception {
        File tool = new File(binDir, "target_tool");
        writeMinimalExecutable(tool);

        UserlandBootstrapManager.ensureTargetExecutable(prefixDir, tool);
        assertTrue("Target tool must be executable", tool.canExecute());
    }

    @Test
    public void testEnsureTargetExecutableResolvesSymlinkTarget() throws Exception {
        File realTool = new File(binDir, "real_tool");
        writeMinimalExecutable(realTool);

        File symlinkTool = new File(binDir, "symlink_tool");
        UserlandTarExtractor.createSymlink("real_tool", symlinkTool);

        UserlandBootstrapManager.ensureTargetExecutable(prefixDir, symlinkTool);
        assertTrue("Real tool resolved via symlink must be executable", realTool.canExecute());
    }

    private static void writeMinimalExecutable(File file) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(file)) {
            // Write minimal ELF header so isElfBinary / isValidElfExecutable recognize it
            byte[] header = new byte[64];
            header[0] = 0x7f;
            header[1] = 'E';
            header[2] = 'L';
            header[3] = 'F';
            header[4] = 2; // 64-bit
            header[5] = 1; // Little endian
            header[6] = 1; // Version
            header[16] = 3; // ET_DYN
            fos.write(header);
        }
    }
}
