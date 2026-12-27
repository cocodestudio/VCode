package com.cocode.vcode.ide.ui.filetree;

import android.app.Activity;
import android.view.LayoutInflater;
import android.widget.FrameLayout;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.data.model.FileNode;
import com.cocode.vcode.ide.databinding.ItemFileTreeNodeBinding;
import com.cocode.vcode.ide.git.model.FileStatus;
import com.cocode.vcode.ide.ui.filetree.helper.FileClipboardHelper;
import com.cocode.vcode.ide.utils.FileUtils;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.IOException;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class FileTreeSafetyTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void copyDirectory_rejectsCopyingFolderIntoSelfOrDescendant() throws IOException {
        File root = tempFolder.newFolder("proj");
        File src = new File(root, "src");
        File nested = new File(src, "nested");
        assertTrue(nested.mkdirs());
        assertTrue(new File(src, "a.js").createNewFile());

        assertFalse(FileUtils.copyDirectory(src, src));
        assertFalse(FileUtils.copyDirectory(src, nested));
        assertEquals(0, nested.listFiles().length);
    }

    @Test
    public void fileTreeAdapter_preservesCutDescendantOpacityAfterGitStatusUpdate() throws IOException {
        Activity activity = Robolectric.buildActivity(Activity.class)
                .create().start().resume().get();
        activity.setTheme(R.style.Theme_VCode);

        File root = tempFolder.newFolder("gitproj");
        File folder = new File(root, "components");
        assertTrue(folder.mkdirs());
        File child = new File(folder, "Button.kt");
        assertTrue(child.createNewFile());

        FileTreeAdapter adapter = new FileTreeAdapter(null, 16, 1.0f);
        adapter.setRootPath(root.getAbsolutePath());
        adapter.setClipboardState(folder, true);
        adapter.setGitStatuses(Collections.singletonMap("components/Button.kt", FileStatus.Type.UNSTAGED_MODIFIED));

        ItemFileTreeNodeBinding binding = ItemFileTreeNodeBinding.inflate(
                LayoutInflater.from(activity), new FrameLayout(activity), false);
        FileTreeAdapter.FileViewHolder holder = new FileTreeAdapter.FileViewHolder(binding, adapter);

        FileNode childNode = new FileNode(child, 2, false, "components/Button.kt", child.lastModified(), true);
        holder.bind(childNode);

        assertEquals(
                "Descendant of cut folder must keep CUT_OPACITY after Git status binding",
                FileTreeAdapter.CUT_OPACITY,
                binding.getRoot().getAlpha(),
                0.001f
        );
    }

    @Test
    public void fileImportHelper_resolvesUniqueFilenameWithoutOverwritingExisting() throws IOException {
        File dir = tempFolder.newFolder("imports");
        File existing = new File(dir, "logo.png");
        assertTrue(existing.createNewFile());

        File firstUnique = FileClipboardHelper.resolveUniqueTarget(dir, "logo.png");
        assertEquals("logo_1.png", firstUnique.getName());
        assertTrue(firstUnique.createNewFile());

        File secondUnique = FileClipboardHelper.resolveUniqueTarget(dir, "logo.png");
        assertEquals("logo_2.png", secondUnique.getName());
    }
}
