package com.cocode.vcode.ide.data.filetree;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FileTreeDiagnosticsAndStatsTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void diagnosticsAggregator_rollsUpErrorAndWarningCountsToAllAncestors() throws IOException {
        File root = tempFolder.newFolder("diag_proj");
        Map<String, DiagnosticCountBadge> perFile = new HashMap<>();
        perFile.put(new File(root, "src/ui/Home.kt").getAbsolutePath(), new DiagnosticCountBadge(2, 1));
        perFile.put(new File(root, "src/ui/Settings.kt").getAbsolutePath(), new DiagnosticCountBadge(0, 3));
        perFile.put(new File(root, "src/Main.kt").getAbsolutePath(), new DiagnosticCountBadge(1, 0));

        Map<String, DiagnosticCountBadge> rolled =
                FileTreeDiagnosticsAggregator.aggregateByPathWithAncestors(root, perFile);

        assertEquals(new DiagnosticCountBadge(2, 1), rolled.get("src/ui/Home.kt"));
        assertEquals(new DiagnosticCountBadge(0, 3), rolled.get("src/ui/Settings.kt"));
        assertEquals(new DiagnosticCountBadge(2, 4), rolled.get("src/ui"));
        assertEquals(new DiagnosticCountBadge(3, 4), rolled.get("src"));
        assertEquals(new DiagnosticCountBadge(3, 4), rolled.get(""));
    }

    @Test
    public void filePropertiesCalculator_computesFileLinesSizePermissionsAndBoundedFolderCounts() throws IOException {
        File root = tempFolder.newFolder("props_proj");
        File src = new File(root, "src");
        assertTrue(src.mkdirs());
        File textFile = new File(src, "App.kt");
        Files.write(textFile.toPath(), "line1\nline2\nline3".getBytes(StandardCharsets.UTF_8));

        File binaryFile = new File(src, "blob.bin");
        try (FileOutputStream out = new FileOutputStream(binaryFile)) {
            out.write(new byte[]{1, 2, 0, 4, 5});
        }

        FilePropertiesCalculator.FilePropertiesSummary textSummary =
                FilePropertiesCalculator.calculate(root, textFile);
        assertFalse(textSummary.isDirectory());
        assertEquals(3, textSummary.getLineCount());
        assertEquals(17L, textSummary.getSizeBytes());
        assertEquals("src/App.kt", textSummary.getRelativePath());
        assertEquals(3, textSummary.getPermissionsString().length());

        FilePropertiesCalculator.FilePropertiesSummary binSummary =
                FilePropertiesCalculator.calculate(root, binaryFile);
        assertEquals(-1, binSummary.getLineCount());

        FilePropertiesCalculator.FilePropertiesSummary dirSummary =
                FilePropertiesCalculator.calculate(root, root);
        assertTrue(dirSummary.isDirectory());
        assertEquals(2, dirSummary.getChildFileCount());
        assertEquals(1, dirSummary.getChildDirCount());
        assertEquals(22L, dirSummary.getSizeBytes());
        assertFalse(dirSummary.isScanTruncated());
    }
}
