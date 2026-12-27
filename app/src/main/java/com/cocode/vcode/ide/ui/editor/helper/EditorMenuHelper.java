package com.cocode.vcode.ide.ui.editor.helper;

import android.content.Intent;
import android.widget.Toast;

import androidx.fragment.app.FragmentManager;

import com.cocode.vcode.ide.FeatureFlags;
import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.ui.editor.EditorActivity;
import com.cocode.vcode.ide.ui.editor.EditorViewModel;
import com.cocode.vcode.ide.ui.git.GitActivity;
import com.cocode.vcode.ide.ui.sheets.common.ActionItem;
import com.cocode.vcode.ide.ui.sheets.common.IconTintMode;
import com.cocode.vcode.ide.ui.sheets.common.OptionsLayoutStyle;
import com.cocode.vcode.ide.ui.sheets.common.OptionsSheetConfig;
import com.cocode.vcode.ide.ui.sheets.common.UnifiedOptionsBottomSheet;
import com.cocode.vcode.ide.ui.sheets.editor.ConsoleBottomSheet;
import com.cocode.vcode.ide.utils.CodeFormatter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

        List<ActionItem> options = new ArrayList<>();
        Map<String, Runnable> actions = new LinkedHashMap<>();

        if (showTextEditingOptions) {
            boolean isVirtual = activeFile.isVirtual();
            if (!isVirtual) {
                options.add(new ActionItem("find", activity.getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_find_hint).replace("...", "/Replace"), null, com.cocode.vcode.ide.editor.ui.R.drawable.ic_magnifying_glass, IconTintMode.DEFAULT));
                actions.put("find", callbacks::onShowFindReplace);

                boolean readOnlyActive = callbacks.isReadOnly();
                options.add(new ActionItem(
                        "read_only",
                        activity.getString(R.string.vcode_read_only),
                        null,
                        readOnlyActive ? R.drawable.ic_lock_open : R.drawable.ic_lock,
                        IconTintMode.DEFAULT,
                        false,
                        readOnlyActive
                ));
                actions.put("read_only", callbacks::onToggleReadOnly);
            }
            if (CodeFormatter.isFormatSupported(files.get(activeIndex).getFileType())) {
                options.add(new ActionItem("format", activity.getString(R.string.vcode_action_format), null, com.cocode.vcode.ide.editor.ui.R.drawable.ic_wand_magic, IconTintMode.DEFAULT));
                actions.put("format", callbacks::onFormatCode);
            }
            if (!isVirtual) {
                options.add(new ActionItem("goto_line", activity.getString(R.string.vcode_go_to_line), null, R.drawable.ic_hashtag, IconTintMode.DEFAULT));
                actions.put("goto_line", callbacks::onGoToLine);

                if (LanguageHub.getInstance().isEmbeddedHost(activeFile.getFileType())) {
                    options.add(new ActionItem("extract_css", activity.getString(R.string.vcode_cmd_extract_css), null, R.drawable.ic_scissors, IconTintMode.DEFAULT));
                    actions.put("extract_css", () -> callbacks.onExtractTags(com.cocode.vcode.ide.utils.TagExtractor.Type.STYLE));

                    options.add(new ActionItem("extract_js", activity.getString(R.string.vcode_cmd_extract_js), null, R.drawable.ic_scissors, IconTintMode.DEFAULT));
                    actions.put("extract_js", () -> callbacks.onExtractTags(com.cocode.vcode.ide.utils.TagExtractor.Type.SCRIPT));
                }
            }
        }

        options.add(new ActionItem("console", activity.getString(R.string.vcode_web_console), null, com.cocode.vcode.ide.editor.ui.R.drawable.ic_terminal, IconTintMode.DEFAULT));
        actions.put("console", () -> {
            ConsoleBottomSheet consoleSheet = new ConsoleBottomSheet();
            consoleSheet.show(fragmentManager, "ConsoleSheet");
        });

        options.add(new ActionItem("terminal", activity.getString(R.string.vcode_terminal), null, com.cocode.vcode.ide.editor.ui.R.drawable.ic_terminal, IconTintMode.DEFAULT));
        actions.put("terminal", viewModel::openTerminal);

        if (FeatureFlags.ENABLE_PACKAGE_MANAGER) {
            options.add(new ActionItem("packages", activity.getString(R.string.vcode_package_manager), null, R.drawable.ic_box, IconTintMode.DEFAULT));
            actions.put("packages", () -> {
                if (viewModel.getProjectRoot() != null) {
                    com.cocode.vcode.ide.ui.packages.PackageManagerActivity.start(activity, viewModel.getProjectRoot());
                } else {
                    Toast.makeText(activity, R.string.vcode_error_project_directory_not_loaded, Toast.LENGTH_SHORT).show();
                }
            });
        }

        options.add(new ActionItem("api_tester", "API Tester", null, com.cocode.vcode.ide.editor.ui.R.drawable.ic_globe, IconTintMode.DEFAULT));
        actions.put("api_tester", viewModel::openApiTester);

        options.add(new ActionItem("git", "Git", null, com.cocode.vcode.ide.editor.ui.R.drawable.ic_git, IconTintMode.DEFAULT));
        actions.put("git", () -> callbacks.onNavigateWithUnsavedCheck(() -> {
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
        }));

        AppSettings settingsForMenu = viewModel.getSettingsLiveData().getValue();
        boolean autoSave = settingsForMenu != null && settingsForMenu.autoSave;
        if (hasOpenFile && !autoSave) {
            options.add(new ActionItem("save_all", "Save All", null, R.drawable.ic_floppy_disk, IconTintMode.DEFAULT));
            actions.put("save_all", () -> {
                viewModel.saveAll();
                Toast.makeText(activity, R.string.vcode_saving_all_files, Toast.LENGTH_SHORT).show();
            });
        }

        // Extension and contributor commands
        List<com.cocode.vcode.ide.core.command.CommandItem> commands =
                com.cocode.vcode.ide.core.command.CommandRegistry.getInstance().getAllCommands();
        if (commands != null && !commands.isEmpty()) {
            for (com.cocode.vcode.ide.core.command.CommandItem cmd : commands) {
                String cat = cmd.getCategory();
                if ("Editor".equalsIgnoreCase(cat) || "General".equalsIgnoreCase(cat)) {
                    int icon = cmd.getIconResId() != 0 ? cmd.getIconResId() : com.cocode.vcode.ide.editor.ui.R.drawable.ic_wand_magic;
                    String actionId = "cmd_" + cmd.getId();
                    options.add(new ActionItem(actionId, cmd.getTitle(), null, icon, IconTintMode.DEFAULT));
                    actions.put(actionId, () -> {
                        try {
                            cmd.execute(activity, viewModel, activeFile);
                        } catch (Throwable t) {
                            android.util.Log.e("EditorMenuHelper", "Error executing command " + cmd.getId(), t);
                        }
                    });
                }
            }
        }

        OptionsSheetConfig config = new OptionsSheetConfig(
                "editor_options",
                null,
                null,
                OptionsLayoutStyle.GRID_3_COL,
                options
        );
        UnifiedOptionsBottomSheet.newInstance(config)
                .setOnOptionSelectedListener(id -> {
                    Runnable action = actions.get(id);
                    if (action != null) action.run();
                })
                .show(fragmentManager, "EditorOptions");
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
