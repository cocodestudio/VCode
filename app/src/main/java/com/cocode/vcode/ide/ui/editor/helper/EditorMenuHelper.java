package com.cocode.vcode.ide.ui.editor.helper;

import android.content.Intent;
import android.widget.Toast;

import androidx.fragment.app.FragmentManager;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.ui.editor.EditorActivity;
import com.cocode.vcode.ide.ui.editor.EditorViewModel;
import com.cocode.vcode.ide.ui.git.GitActivity;
import com.cocode.vcode.ide.ui.sheets.editor.EditorOptionsBottomSheet;
import com.cocode.vcode.ide.utils.CodeFormatter;

import java.util.ArrayList;
import java.util.List;

/**
 * Helper for managing popup menus, options, and actions in the editor toolbar.
 */
public class EditorMenuHelper {

    public static void showOverflowMenu(EditorActivity activity, EditorViewModel viewModel, FragmentManager fragmentManager, String projectName, MenuCallbacks callbacks) {
        int activeIndex = viewModel.getActiveTabIndex().getValue() != null ? viewModel.getActiveTabIndex().getValue() : -1;
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        boolean hasOpenFile = files != null && activeIndex >= 0 && activeIndex < files.size();
        boolean showTextEditingOptions = false;
        EditorFile activeFile = hasOpenFile ? files.get(activeIndex) : null;

        if (hasOpenFile && activeFile != null) {
            FileType type = activeFile.getFileType();
            boolean isBinary = activeFile.isBinaryAsset();

            boolean supportsPreview = LanguageHub.getInstance().supportsInlinePreview(type);
            String relPath = activeFile.getRelativePath(viewModel.getProjectRoot());
            boolean isPreviewMode = supportsPreview && viewModel.getPreviewState(relPath);

            if (!isBinary && !isPreviewMode) {
                showTextEditingOptions = true;
            }
        }

        List<EditorOptionsBottomSheet.Option> options = new ArrayList<>();

        if (showTextEditingOptions) {
            boolean isVirtual = activeFile.isVirtual();
            if (!isVirtual) {
                options.add(new EditorOptionsBottomSheet.Option(com.cocode.vcode.ide.editor.ui.R.drawable.ic_magnifying_glass, activity.getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_find_hint).replace("...", "/Replace"), callbacks::onShowFindReplace));
                options.add(new EditorOptionsBottomSheet.Option(R.drawable.ic_lock, activity.getString(R.string.vcode_read_only), true, callbacks.isReadOnly(), callbacks::onToggleReadOnly));
            }
            if (CodeFormatter.isFormatSupported(files.get(activeIndex).getFileType())) {
                options.add(new EditorOptionsBottomSheet.Option(R.drawable.ic_wand_magic, activity.getString(R.string.vcode_cmd_format_document), callbacks::onFormatCode));
            }
            if (!isVirtual) {
                options.add(new EditorOptionsBottomSheet.Option(R.drawable.ic_arrow_right, activity.getString(R.string.vcode_go_to_line), callbacks::onGoToLine));

                if (LanguageHub.getInstance().isEmbeddedHost(activeFile.getFileType())) {
                    options.add(new EditorOptionsBottomSheet.Option(R.drawable.ic_scissors, activity.getString(R.string.vcode_cmd_extract_css), () -> callbacks.onExtractTags(com.cocode.vcode.ide.utils.TagExtractor.Type.STYLE)));
                    options.add(new EditorOptionsBottomSheet.Option(R.drawable.ic_scissors, activity.getString(R.string.vcode_cmd_extract_js), () -> callbacks.onExtractTags(com.cocode.vcode.ide.utils.TagExtractor.Type.SCRIPT)));
                }
            }
        }

        options.add(new EditorOptionsBottomSheet.Option(com.cocode.vcode.ide.editor.ui.R.drawable.ic_terminal, activity.getString(R.string.vcode_web_console), () -> {
            com.cocode.vcode.ide.ui.sheets.editor.ConsoleBottomSheet consoleSheet = new com.cocode.vcode.ide.ui.sheets.editor.ConsoleBottomSheet();
            consoleSheet.show(fragmentManager, "ConsoleSheet");
        }));

        options.add(new EditorOptionsBottomSheet.Option(com.cocode.vcode.ide.editor.ui.R.drawable.ic_terminal, activity.getString(R.string.vcode_terminal), () -> viewModel.openTerminal()));

        options.add(new EditorOptionsBottomSheet.Option(R.drawable.ic_box, activity.getString(R.string.vcode_package_manager), () -> {
            if (viewModel.getProjectRoot() != null) {
                com.cocode.vcode.ide.ui.packages.PackageManagerActivity.start(activity, viewModel.getProjectRoot());
            } else {
                Toast.makeText(activity, R.string.vcode_error_project_directory_not_loaded, Toast.LENGTH_SHORT).show();
            }
        }));

        options.add(new EditorOptionsBottomSheet.Option(com.cocode.vcode.ide.editor.ui.R.drawable.ic_globe, "API Tester", () -> viewModel.openApiTester()));

        options.add(new EditorOptionsBottomSheet.Option(com.cocode.vcode.ide.editor.ui.R.drawable.ic_git, "Git", () -> callbacks.onNavigateWithUnsavedCheck(() -> {
            Intent navToGit = new Intent(activity, GitActivity.class);
            if (viewModel.getProjectRoot() != null) {
                navToGit.putExtra("project_path", viewModel.getProjectRoot().getAbsolutePath());
                navToGit.putExtra("project_name", projectName);
                AppSettings settings = viewModel.getSettingsLiveData().getValue();
                if (settings != null && settings.gitDefaultBranch != null) {
                    navToGit.putExtra("default_branch", settings.gitDefaultBranch);
                }
                activity.startActivity(navToGit);
            } else {
                Toast.makeText(activity, R.string.vcode_error_project_directory_not_loaded, Toast.LENGTH_SHORT).show();
            }
        })));

        AppSettings settingsForMenu = viewModel.getSettingsLiveData().getValue();
        boolean autoSave = settingsForMenu != null && settingsForMenu.autoSave;
        if (hasOpenFile && !autoSave) {
            options.add(new EditorOptionsBottomSheet.Option(R.drawable.ic_floppy_disk, "Save All", () -> {
                viewModel.saveAll();
                Toast.makeText(activity, R.string.vcode_saving_all_files, Toast.LENGTH_SHORT).show();
            }));
        }

        // Extension and contributor commands
        List<com.cocode.vcode.ide.core.command.CommandItem> commands =
                com.cocode.vcode.ide.core.command.CommandRegistry.getInstance().getAllCommands();
        if (commands != null && !commands.isEmpty()) {
            for (com.cocode.vcode.ide.core.command.CommandItem cmd : commands) {
                String cat = cmd.getCategory();
                if ("Editor".equalsIgnoreCase(cat) || "General".equalsIgnoreCase(cat)) {
                    int icon = cmd.getIconResId() != 0 ? cmd.getIconResId() : R.drawable.ic_wand_magic;
                    options.add(new EditorOptionsBottomSheet.Option(icon, cmd.getTitle(), () -> {
                        try {
                            cmd.execute(activity, viewModel, activeFile);
                        } catch (Throwable t) {
                            android.util.Log.e("EditorMenuHelper", "Error executing command " + cmd.getId(), t);
                        }
                    }));
                }
            }
        }

        EditorOptionsBottomSheet bottomSheet = new EditorOptionsBottomSheet();
        bottomSheet.setOptions(options);
        bottomSheet.show(fragmentManager, "EditorOptions");
    }

    public interface MenuCallbacks {
        void onShowFindReplace();

        void onToggleReadOnly();

        void onFormatCode();

        void onGoToLine();

        void onExtractTags(com.cocode.vcode.ide.utils.TagExtractor.Type type);

        void onNavigateWithUnsavedCheck(Runnable action);

        boolean isReadOnly();
    }
}
