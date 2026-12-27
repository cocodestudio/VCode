package com.cocode.vcode.ide.ui.filetree;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.cocode.vcode.ide.FeatureFlags;
import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.model.FileNode;
import com.cocode.vcode.ide.databinding.FragmentFileTreeBinding;
import com.cocode.vcode.ide.data.repository.ProjectRepository;
import com.cocode.vcode.ide.ui.editor.EditorViewModel;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.ui.filetree.helper.FileClipboardHelper;
import com.cocode.vcode.ide.ui.filetree.helper.FileImportHelper;
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog;
import com.cocode.vcode.ide.ui.sheets.common.UnifiedInputPresets;
import com.cocode.vcode.ide.ui.sheets.files.ProjectSearchBottomSheet;
import com.cocode.vcode.ide.ui.util.UiUtils;
import com.cocode.vcode.ide.utils.FontManager;
import com.cocode.vcode.ide.git.core.GitCredentialStore;
import com.cocode.vcode.ide.git.core.GitRepository;
import com.cocode.vcode.ide.git.core.GitWorkspaceSyncHelper;
import com.cocode.vcode.ide.git.model.FileStatus;
import com.cocode.vcode.ide.git.model.GitFileItem;
import com.cocode.vcode.ide.ui.diff.DiffViewerActivity;
import com.cocode.vcode.ide.ui.git.GitBlameActivity;
import com.cocode.vcode.ide.ui.github.ShareGistDialogFragment;
import com.cocode.vcode.ide.ui.sheets.git.FileHistoryDialogFragment;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FileUtils;
import com.cocode.vcode.ide.views.CustomPopupMenu;
import com.cocode.vcode.ide.views.compose.menu.QuickActionItem;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.List;

/**
 * FileTreeFragment displays the project's file explorer.
 * It provides tools for navigating the project structure, creating/deleting files,
 * and importing assets from the device filesystem. It also visualizes Git statuses
 * on a per-file basis.
 */
public class FileTreeFragment extends Fragment implements FileTreeAdapter.FileTreeListener {

    private static final String KEY_PENDING_IMPORT_DEST = "pending_import_destination";

    private FragmentFileTreeBinding binding;
    private EditorViewModel viewModel;
    private FileTreeAdapter adapter;
    private FileSelectionListener selectionListener;
    private File selectedImportDestination = null;
    /**
     * Result launcher for importing multiple files from the system picker.
     */
    private final ActivityResultLauncher<String> importFilesLauncher = registerForActivityResult(
            new ActivityResultContracts.GetMultipleContents(), uris -> {
                if (uris != null && !uris.isEmpty()) {
                    copyUrisToProject(uris);
                }
            }
    );
    /**
     * Result launcher for importing an entire directory tree from the system picker.
     */
    private final ActivityResultLauncher<Uri> importFolderLauncher = registerForActivityResult(
            new ActivityResultContracts.OpenDocumentTree(), uri -> {
                if (uri != null) {
                    copyFolderToProject(uri);
                }
            }
    );
    private DrawerLayout.DrawerListener drawerListener = null;
    private DrawerLayout attachedDrawerLayout = null;
    @Nullable
    private CustomPopupMenu activeContextPopup = null;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    @Nullable
    private Runnable pendingJumpRunnable = null;
    @Nullable
    private Boolean cachedIsGitRepo = null;

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        // Verify that the parent activity implements the selection listener
        if (context instanceof FileSelectionListener) {
            selectionListener = (FileSelectionListener) context;
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = FragmentFileTreeBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        // Initialize the tree adapter using the shared indent dimen resource
        int indentPx = getResources().getDimensionPixelSize(com.cocode.vcode.ide.editor.ui.R.dimen.vcode_file_tree_indent_per_level);
        float density = getResources().getDisplayMetrics().density;
        int indentDp = Math.max(1, Math.round(indentPx / Math.max(density, 0.5f)));
        adapter = new FileTreeAdapter(this, indentDp, density);
        binding.rvFileTree.setLayoutManager(new LinearLayoutManager(getContext()));
        binding.rvFileTree.setItemAnimator(null);
        binding.rvFileTree.setAdapter(adapter);

        // Apply specialized UI fonts
        FontManager fm = FontManager.getInstance();
        binding.tvFileExplorer.setTypeface(fm.getUiSemiBold(requireContext()));
        binding.tvEmptyFileTreeTitle.setTypeface(fm.getUiSemiBold(requireContext()));
        binding.tvEmptyFileTreeDesc.setTypeface(fm.getUiFont(requireContext()));

        // Support right-clicking on empty space in file tree to reveal root actions (Paste, Find in Files)
        binding.rvFileTree.setOnGenericMotionListener((v, event) -> {
            if (event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) {
                if (event.getAction() == MotionEvent.ACTION_BUTTON_PRESS && event.getActionButton() == MotionEvent.BUTTON_SECONDARY) {
                    View child = binding.rvFileTree.findChildViewUnder(event.getX(), event.getY());
                    if (child == null && viewModel != null && viewModel.getProjectRoot() != null) {
                        onNodeContextMenu(binding.rvFileTree, new FileNode(viewModel.getProjectRoot(), 0), event.getX(), event.getY());
                        return true;
                    }
                }
            }
            return false;
        });

        binding.rvFileTree.setOnContextClickListener(v -> {
            if (viewModel != null && viewModel.getProjectRoot() != null) {
                onNodeContextMenu(binding.rvFileTree, new FileNode(viewModel.getProjectRoot(), 0), v.getWidth() / 2f, v.getHeight() / 2f);
                return true;
            }
            return false;
        });

        // Bind to the Activity-scoped EditorViewModel
        viewModel = new ViewModelProvider(requireActivity()).get(EditorViewModel.class);

        if (savedInstanceState != null) {
            String pendingPath = savedInstanceState.getString(KEY_PENDING_IMPORT_DEST);
            if (pendingPath != null && !pendingPath.isEmpty()) {
                selectedImportDestination = new File(pendingPath);
            }
        }

        setupObservers();

        // Wire up interaction listeners
        binding.btnRefresh.setOnClickListener(v -> viewModel.refreshFileTree());

        setupDrawerListener(view);
    }

    private void setupDrawerListener(View view) {
        if (getActivity() != null) {
            DrawerLayout dl = getActivity().findViewById(R.id.drawer_layout);
            if (dl != null) {
                attachedDrawerLayout = dl;
                drawerListener = new DrawerLayout.SimpleDrawerListener() {
                    @Override
                    public void onDrawerClosed(@NonNull View drawerView) {
                        clearClipboardState();
                    }
                };
                attachedDrawerLayout.addDrawerListener(drawerListener);
                return;
            }
        }
        view.post(() -> {
            if (!isAdded() || attachedDrawerLayout != null) return;
            ViewParent parent = view.getParent();
            while (parent != null) {
                if (parent instanceof DrawerLayout) {
                    attachedDrawerLayout = (DrawerLayout) parent;
                    drawerListener = new DrawerLayout.SimpleDrawerListener() {
                        @Override
                        public void onDrawerClosed(@NonNull View drawerView) {
                            clearClipboardState();
                        }
                    };
                    attachedDrawerLayout.addDrawerListener(drawerListener);
                    break;
                }
                parent = parent.getParent();
            }
        });
    }

    /**
     * Clears any active clipboard cut/copy state and restores normal node opacity.
     */
    public void clearClipboardState() {
        if (adapter != null) {
            adapter.clearClipboardState();
        }
    }

    /**
     * Connects reactive data streams from the ViewModel to update the file tree.
     */
    private void setupObservers() {
        // Observe the structural file tree data
        viewModel.getFileTree().observe(getViewLifecycleOwner(), nodes -> {
            if (nodes != null && viewModel.getProjectRoot() != null) {
                adapter.setRootPath(viewModel.getProjectRoot().getAbsolutePath());
                adapter.setProjectName(viewModel.getProjectName());
                adapter.setTree(nodes);
                boolean isEmpty = nodes.isEmpty();
                binding.layoutEmptyFileTree.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
                binding.rvFileTree.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
            }
        });

        // Observe Git statuses and update the UI dots based on user preferences
        viewModel.getGitStatuses().observe(getViewLifecycleOwner(), statuses -> {
            AppSettings settings = viewModel.getSettingsLiveData().getValue();
            if (settings != null && settings.gitShowFileTreeStatus && statuses != null) {
                adapter.setGitStatuses(statuses);
            } else {
                adapter.setGitStatuses(new HashMap<>());
            }
        });

        viewModel.getIgnoredPaths().observe(getViewLifecycleOwner(), ignored -> {
            adapter.setIgnoredPaths(ignored != null ? ignored : Collections.emptySet());
        });

        viewModel.getGitRepoSummary().observe(getViewLifecycleOwner(), summary -> {
            cachedIsGitRepo = summary != null && summary.isGitRepo;
        });

        // Monitor settings changes to toggle Git status visibility instantly
        viewModel.getSettingsLiveData().observe(getViewLifecycleOwner(), settings -> {
            if (settings != null) {
                if (settings.gitShowFileTreeStatus && viewModel.getGitStatuses().getValue() != null) {
                    adapter.setGitStatuses(viewModel.getGitStatuses().getValue());
                } else {
                    adapter.setGitStatuses(new HashMap<>());
                }
            }
        });

        // FileOperationManager updates notifications independently.
    }

    /**
     * Copies a list of selected system URIs into the project root directory.
     */
    private void copyUrisToProject(List<Uri> uris) {
        File root = selectedImportDestination != null ? selectedImportDestination : viewModel.getProjectRoot();
        FileImportHelper.copyUrisToProject(requireContext(), uris, root, () -> {
            viewModel.refreshFileTree();
            if (viewModel.getProjectRoot() != null) {
                WorkspaceIndex.getInstance().indexProjectIncremental(viewModel.getProjectRoot());
            }
        });
    }

    /**
     * Copies an entire directory structure from a system SAF Uri into the project root.
     */
    private void copyFolderToProject(Uri treeUri) {
        File root = selectedImportDestination != null ? selectedImportDestination : viewModel.getProjectRoot();
        FileImportHelper.copyFolderToProject(requireContext(), treeUri, root, () -> {
            viewModel.refreshFileTree();
            if (viewModel.getProjectRoot() != null) {
                WorkspaceIndex.getInstance().indexProjectIncremental(viewModel.getProjectRoot());
            }
        });
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (selectedImportDestination != null) {
            outState.putString(KEY_PENDING_IMPORT_DEST, selectedImportDestination.getAbsolutePath());
        }
    }

    private void launchImportFiles(@Nullable File targetFile) {
        selectedImportDestination = resolveImportDestination(targetFile);
        importFilesLauncher.launch("*/*");
    }

    private void launchImportFolder(@Nullable File targetFile) {
        selectedImportDestination = resolveImportDestination(targetFile);
        importFolderLauncher.launch(null);
    }

    @Nullable
    private File resolveImportDestination(@Nullable File targetFile) {
        if (targetFile == null) {
            return viewModel != null ? viewModel.getProjectRoot() : null;
        }
        if (targetFile.isDirectory()) {
            return targetFile;
        }
        File parent = targetFile.getParentFile();
        return parent != null ? parent : (viewModel != null ? viewModel.getProjectRoot() : null);
    }


    @Override
    public void onFileClick(File file) {
        if (!file.isDirectory()) {
            if (selectionListener != null) {
                // Notify the EditorActivity to load the selected file
                selectionListener.onFileSelected(new FileNode(file, 0));
            }
        }
    }

    @Override
    public void onNodeLongClick(View anchor, FileNode node) {
        onNodeContextMenu(anchor, node, anchor.getWidth() / 2f, anchor.getHeight() / 2f);
    }

    @Override
    public void onNodeContextMenu(View anchor, FileNode node, float x, float y) {
        if (!isAdded() || getContext() == null) return;
        dismissActiveContextPopup();
        File file = node.getFile();
        boolean isRoot = viewModel.getProjectRoot() != null && file.getAbsolutePath().equals(viewModel.getProjectRoot().getAbsolutePath());

        File clipboardFile = adapter.getClipboardFile();
        boolean canPaste = clipboardFile != null && clipboardFile.exists();

        int[] anchorLocation = new int[2];
        anchor.getLocationOnScreen(anchorLocation);
        int clickXOnScreen = anchorLocation[0] + (int) x;
        int clickYOnScreen = anchorLocation[1] + (int) y;

        CustomPopupMenu popup = new CustomPopupMenu(requireContext(), anchor)
                .setWidth(UiUtils.dpToPx(requireContext(), isRoot ? 220 : 248))
                .setOnDismissListener(() -> activeContextPopup = null);

        if (isRoot) {
            if (canPaste) {
                popup.addItem(R.drawable.ic_file_plus, getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_action_paste), () -> performPaste(file));
                popup.addDivider();
            }
            popup.addItem(R.drawable.ic_file_plus, getString(R.string.vcode_import_files), () -> launchImportFiles(file));
            popup.addItem(R.drawable.ic_folder_plus, getString(R.string.vcode_import_folder), () -> launchImportFolder(file));
            popup.addDivider();
            if (FeatureFlags.ENABLE_PACKAGE_MANAGER) {
                popup.addItem(R.drawable.ic_box, getString(R.string.vcode_package_manager), this::showPackageManager);
                popup.addDivider();
            }
            addFindInFilesPopupItem(popup, file, node);
        } else {
            List<QuickActionItem> quickActions = new ArrayList<>(4);
            quickActions.add(popup.createQuickAction(
                    getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_action_rename),
                    com.cocode.vcode.ide.editor.ui.R.drawable.ic_pen,
                    false,
                    true,
                    () -> showRenameDialog(file)
            ));
            quickActions.add(popup.createQuickAction(
                    getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_action_copy),
                    com.cocode.vcode.ide.editor.ui.R.drawable.ic_copy,
                    false,
                    true,
                    () -> adapter.setClipboardState(file, false)
            ));
            quickActions.add(popup.createQuickAction(
                    getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_action_cut),
                    R.drawable.ic_scissors,
                    false,
                    true,
                    () -> adapter.setClipboardState(file, true)
            ));
            quickActions.add(popup.createQuickAction(
                    getString(R.string.vcode_action_delete),
                    R.drawable.ic_trash,
                    true,
                    true,
                    () -> showDeleteDialog(file)
            ));
            popup.addQuickActionRow(quickActions);
            popup.addDivider();

            if (canPaste) {
                popup.addItem(R.drawable.ic_file_plus, getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_action_paste), () -> {
                    File destDir = file.isDirectory() ? file : file.getParentFile();
                    performPaste(destDir);
                });
            }

            popup.addSubmenuItem(
                    com.cocode.vcode.ide.editor.ui.R.drawable.ic_copy,
                    getString(R.string.vcode_copy_path),
                    null,
                    () -> showCopyPathPopup(anchor, file, clickXOnScreen, clickYOnScreen)
            );
            popup.addSubmenuItem(
                    R.drawable.ic_file_plus,
                    getString(R.string.vcode_file_tree_import),
                    null,
                    () -> showImportPopup(anchor, file, clickXOnScreen, clickYOnScreen)
            );

            popup.addDivider();

            if (FeatureFlags.ENABLE_PACKAGE_MANAGER && "package.json".equals(file.getName())) {
                popup.addItem(R.drawable.ic_box, getString(R.string.vcode_package_manager), this::showPackageManager);
            }
            addFindInFilesPopupItem(popup, file, node);
            if (!file.isDirectory()) {
                popup.addItem(com.cocode.vcode.ide.editor.ui.R.drawable.ic_magnifying_glass, getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_find_usages), () -> {
                    List<LspLocation> usages = WorkspaceIndex.getInstance().findFileUsages(file.getName());
                    if (usages == null || usages.isEmpty()) {
                        Toast.makeText(getContext(), com.cocode.vcode.ide.editor.ui.R.string.vcode_no_usages_found, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    ProjectSearchBottomSheet searchSheet = new ProjectSearchBottomSheet();
                    searchSheet.setUsages(getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_find_usages), file.getName(), usages);
                    searchSheet.setListener(this::navigateToSearchResult);
                    searchSheet.show(getChildFragmentManager(), "FindUsages");
                });
            }

            File projectRoot = viewModel.getProjectRoot();
            boolean isGitRepo = cachedIsGitRepo != null
                    ? cachedIsGitRepo
                    : (projectRoot != null && new File(projectRoot, ".git").exists());
            String relPath = isGitRepo ? FileUtils.getRelativePath(projectRoot, file) : "";
            boolean isSignedInToGitHub = !file.isDirectory() && new GitCredentialStore().hasCredentials(requireContext());
            boolean showGitRow = (isGitRepo && relPath != null && !relPath.isEmpty()) || isSignedInToGitHub;

            if (showGitRow) {
                popup.addDivider();
                Map<String, FileStatus.Type> statuses = viewModel.getGitStatuses().getValue();
                FileStatus.Type status = (statuses != null && relPath != null) ? statuses.get(relPath) : null;
                Set<String> ignored = viewModel.getIgnoredPaths().getValue();
                boolean isIgnored = ignored != null && relPath != null && ignored.contains(relPath);
                Integer dotColor = resolveGitStatusDotColor(status);

                popup.addSubmenuItem(
                        com.cocode.vcode.ide.editor.ui.R.drawable.ic_git,
                        getString(R.string.vcode_file_tree_git_and_github),
                        dotColor,
                        () -> openGitActionsSheet(projectRoot, file, relPath != null ? relPath : "", isGitRepo, status, isIgnored, isSignedInToGitHub)
                );
            }
        }

        List<com.cocode.vcode.ide.core.command.CommandItem> fileCommands =
                com.cocode.vcode.ide.core.command.CommandRegistry.getInstance().getAllCommands();
        boolean hasCustomFileCommand = false;
        for (com.cocode.vcode.ide.core.command.CommandItem cmd : fileCommands) {
            if ("File".equalsIgnoreCase(cmd.getCategory()) || "FileTree".equalsIgnoreCase(cmd.getCategory())) {
                if (!hasCustomFileCommand) {
                    popup.addDivider();
                    hasCustomFileCommand = true;
                }
                int icon = cmd.getIconResId() != 0 ? cmd.getIconResId() : com.cocode.vcode.ide.editor.ui.R.drawable.ic_terminal;
                popup.addItem(icon, cmd.getTitle(), () -> {
                    try {
                        cmd.execute(file, node);
                    } catch (Throwable t) {
                        android.util.Log.e("FileTreeFragment", "Error executing file command " + cmd.getId(), t);
                    }
                });
            }
        }

        activeContextPopup = popup;
        popup.showAtAnchorRect(anchor, clickXOnScreen, clickYOnScreen, clickXOnScreen, clickYOnScreen);
    }

    @Nullable
    private Integer resolveGitStatusDotColor(@Nullable FileStatus.Type status) {
        if (status == null || getContext() == null) return null;
        int colorRes;
        switch (status) {
            case CONFLICTED:
                colorRes = com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_error;
                break;
            case STAGED_ADDED:
            case STAGED_MODIFIED:
            case STAGED_DELETED:
                colorRes = com.cocode.vcode.ide.editor.ui.R.color.vcode_git_staged_color;
                break;
            case UNSTAGED_MODIFIED:
            case UNSTAGED_DELETED:
                colorRes = com.cocode.vcode.ide.editor.ui.R.color.vcode_git_modified_color;
                break;
            case UNTRACKED:
                colorRes = com.cocode.vcode.ide.editor.ui.R.color.vcode_git_untracked_color;
                break;
            default:
                return null;
        }
        return ContextCompat.getColor(requireContext(), colorRes);
    }

    private void openGitActionsSheet(@Nullable File projectRoot,
                                     @NonNull File file,
                                     @NonNull String relPath,
                                     boolean isGitRepo,
                                     @Nullable FileStatus.Type status,
                                     boolean isIgnored,
                                     boolean isSignedInToGitHub) {
        if (!isAdded() || getContext() == null) return;
        String projectPath = projectRoot != null ? projectRoot.getAbsolutePath() : "";
        boolean isStaged = status == FileStatus.Type.STAGED_ADDED
                || status == FileStatus.Type.STAGED_MODIFIED
                || status == FileStatus.Type.STAGED_DELETED;
        String code = status == FileStatus.Type.CONFLICTED ? "U" : "M";

        FileTreeGitActionsDialogFragment.show(
                getChildFragmentManager(),
                projectPath,
                file.getName(),
                relPath,
                file.isDirectory(),
                isGitRepo,
                status,
                isIgnored,
                isSignedInToGitHub,
                new FileTreeGitActionsListener() {
                    @Override
                    public void onViewDiff() {
                        if (projectRoot == null || !isAdded()) return;
                        GitFileItem item = new GitFileItem(relPath, file.getName(), code, isStaged);
                        startActivity(DiffViewerActivity.newIntent(requireContext(), projectRoot.getAbsolutePath(), item));
                    }

                    @Override
                    public void onStage() {
                        if (projectRoot == null) return;
                        runGitFileAction(projectRoot, repo -> repo.stageFile(relPath));
                    }

                    @Override
                    public void onUnstage() {
                        if (projectRoot == null) return;
                        runGitFileAction(projectRoot, repo -> repo.unstageFile(relPath));
                    }

                    @Override
                    public void onDiscardChanges() {
                        if (projectRoot == null || !isAdded()) return;
                        UnifiedConfirmDialog.showDelete(
                                getChildFragmentManager(),
                                requireContext(),
                                UnifiedConfirmDialog.DeleteType.DISCARD,
                                file.getName(),
                                null,
                                () -> runGitDiscardAction(projectRoot, relPath)
                        );
                    }

                    @Override
                    public void onAddToGitIgnore() {
                        if (projectRoot == null) return;
                        runGitFileAction(projectRoot, repo -> {
                            repo.addToGitIgnore(relPath);
                            ExecutorProvider.getInstance().runOnMain(() -> {
                                if (isAdded()) {
                                    Toast.makeText(
                                            requireContext(),
                                            getString(R.string.vcode_git_added_to_gitignore, file.getName()),
                                            Toast.LENGTH_SHORT
                                    ).show();
                                }
                            });
                        });
                    }

                    @Override
                    public void onViewHistory() {
                        if (projectRoot == null || !isAdded()) return;
                        FileHistoryDialogFragment.show(
                                getChildFragmentManager(),
                                projectRoot.getAbsolutePath(),
                                relPath
                        );
                    }

                    @Override
                    public void onViewBlame() {
                        if (projectRoot == null || !isAdded()) return;
                        startActivity(GitBlameActivity.newIntent(
                                requireContext(),
                                projectRoot.getAbsolutePath(),
                                relPath
                        ));
                    }

                    @Override
                    public void onOpenOnGitHub(@NonNull String resolvedUrl) {
                        if (!isAdded()) return;
                        try {
                            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(resolvedUrl)));
                        } catch (Exception e) {
                            Toast.makeText(requireContext(), R.string.vcode_could_not_open_url, Toast.LENGTH_SHORT).show();
                        }
                    }

                    @Override
                    public void onShareAsGist() {
                        shareFileAsGist(file);
                    }
                }
        );
    }

    private static final long MAX_GIST_SHARE_BYTES = 512L * 1024L;

    private void shareFileAsGist(File file) {
        if (file == null) {
            return;
        }
        ExecutorProvider.getInstance().runOnIo(() -> {
            if (!file.isFile()) {
                return;
            }
            if (file.length() > MAX_GIST_SHARE_BYTES) {
                ExecutorProvider.getInstance().runOnMain(() -> {
                    if (isAdded()) {
                        Toast.makeText(requireContext(), R.string.vcode_github_gist_too_large_error, Toast.LENGTH_SHORT).show();
                    }
                });
                return;
            }
            byte[] bytes;
            try (FileInputStream in = new FileInputStream(file)) {
                int len = (int) file.length();
                bytes = new byte[Math.max(0, len)];
                int offset = 0;
                while (offset < bytes.length) {
                    int read = in.read(bytes, offset, bytes.length - offset);
                    if (read < 0) break;
                    offset += read;
                }
                if (offset < bytes.length) {
                    byte[] trimmed = new byte[offset];
                    System.arraycopy(bytes, 0, trimmed, 0, offset);
                    bytes = trimmed;
                }
            } catch (Exception e) {
                ExecutorProvider.getInstance().runOnMain(() -> {
                    if (isAdded()) {
                        Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                });
                return;
            }
            int probeLen = Math.min(bytes.length, 8192);
            for (int i = 0; i < probeLen; i++) {
                if (bytes[i] == 0) {
                    ExecutorProvider.getInstance().runOnMain(() -> {
                        if (isAdded()) {
                            Toast.makeText(requireContext(), R.string.vcode_github_gist_binary_error, Toast.LENGTH_SHORT).show();
                        }
                    });
                    return;
                }
            }
            String content = new String(bytes, StandardCharsets.UTF_8);
            ExecutorProvider.getInstance().runOnMain(() -> {
                if (isAdded()) {
                    ShareGistDialogFragment.show(getChildFragmentManager(), file.getName(), content);
                }
            });
        });
    }

    private void runGitFileAction(File projectRoot, GitFileOperation op) {
        ExecutorProvider.getInstance().runOnIo(() -> {
            GitRepository repo = new GitRepository();
            try {
                repo.openRepository(projectRoot);
                op.run(repo);
                viewModel.refreshGitStatuses();
            } catch (Exception e) {
                ExecutorProvider.getInstance().runOnMain(() -> {
                    if (isAdded()) {
                        Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                });
            } finally {
                repo.close();
            }
        });
    }

    private void runGitDiscardAction(File projectRoot, String relPath) {
        ExecutorProvider.getInstance().runOnIo(() -> {
            GitRepository repo = new GitRepository();
            try {
                repo.openRepository(projectRoot);
                GitWorkspaceSyncHelper.PreMutationSnapshot pre = GitWorkspaceSyncHelper.capturePreState(repo);
                repo.discardFile(relPath);
                GitWorkspaceSyncHelper.syncAfterGitMutation(
                        repo, projectRoot, pre, Collections.singletonList(relPath), true);
                viewModel.refreshGitStatuses();
            } catch (Exception e) {
                ExecutorProvider.getInstance().runOnMain(() -> {
                    if (isAdded()) {
                        Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                });
            } finally {
                repo.close();
            }
        });
    }

    private interface GitFileOperation {
        void run(GitRepository repo) throws Exception;
    }

    private void addFindInFilesPopupItem(CustomPopupMenu popup, File file, FileNode node) {
        popup.addItem(com.cocode.vcode.ide.editor.ui.R.drawable.ic_magnifying_glass, getString(R.string.vcode_find_in_files), () -> {
            if (file.isDirectory()) {
                ProjectSearchBottomSheet searchSheet = new ProjectSearchBottomSheet();
                searchSheet.setProjectRoot(file);
                searchSheet.setListener(this::navigateToSearchResult);
                searchSheet.show(getChildFragmentManager(), "ProjectSearch");
            } else if (selectionListener != null) {
                selectionListener.onFindInFile(node);
            }
        });
    }

    private void navigateToSearchResult(File searchedFile, int lineNumber, int column) {
        if (selectionListener != null) {
            selectionListener.onFileSelected(new FileNode(searchedFile, 0));
            if (getActivity() instanceof com.cocode.vcode.ide.ui.editor.EditorActivity) {
                com.cocode.vcode.ide.ui.editor.EditorActivity editorActivity = (com.cocode.vcode.ide.ui.editor.EditorActivity) getActivity();
                if (pendingJumpRunnable != null) {
                    mainHandler.removeCallbacks(pendingJumpRunnable);
                }
                pendingJumpRunnable = () -> {
                    pendingJumpRunnable = null;
                    if (isAdded() && !editorActivity.isFinishing() && !editorActivity.isDestroyed()) {
                        editorActivity.jumpToPosition(lineNumber, column);
                    }
                };
                mainHandler.postDelayed(pendingJumpRunnable, 500);
            }
        }
    }

    private void showCopyPathPopup(View anchor, File file, int anchorX, int anchorY) {
        if (!isAdded() || getContext() == null) return;
        dismissActiveContextPopup();
        CustomPopupMenu popup = new CustomPopupMenu(requireContext(), anchor)
                .setWidth(UiUtils.dpToPx(requireContext(), 248))
                .setOnDismissListener(() -> activeContextPopup = null)
                .addItem(com.cocode.vcode.ide.editor.ui.R.drawable.ic_copy, getString(R.string.vcode_absolute_path), () -> {
                    copyToSystemClipboard("Absolute Path", file.getAbsolutePath());
                })
                .addItem(com.cocode.vcode.ide.editor.ui.R.drawable.ic_copy, getString(R.string.vcode_relative_path), () -> {
                    if (viewModel.getProjectRoot() != null) {
                        String relPath = FileUtils.getRelativePath(viewModel.getProjectRoot(), file);
                        if (relPath != null && !relPath.isEmpty()) {
                            copyToSystemClipboard("Relative Path", relPath);
                        }
                    }
                });
        activeContextPopup = popup;
        popup.showAtAnchorRect(anchor, anchorX, anchorY, anchorX, anchorY);
    }

    private void showImportPopup(View anchor, File file, int anchorX, int anchorY) {
        if (!isAdded() || getContext() == null) return;
        dismissActiveContextPopup();
        CustomPopupMenu popup = new CustomPopupMenu(requireContext(), anchor)
                .setWidth(UiUtils.dpToPx(requireContext(), 248))
                .setOnDismissListener(() -> activeContextPopup = null)
                .addItem(R.drawable.ic_file_plus, getString(R.string.vcode_import_files), () -> launchImportFiles(file))
                .addItem(R.drawable.ic_folder_plus, getString(R.string.vcode_import_folder), () -> launchImportFolder(file));
        activeContextPopup = popup;
        popup.showAtAnchorRect(anchor, anchorX, anchorY, anchorX, anchorY);
    }

    private void dismissActiveContextPopup() {
        if (activeContextPopup != null) {
            activeContextPopup.dismissImmediate();
            activeContextPopup = null;
        }
    }

    private void copyToSystemClipboard(String label, String text) {
        ClipboardManager clipboard = (ClipboardManager) requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = ClipData.newPlainText(label, text);
        if (clipboard != null) {
            clipboard.setPrimaryClip(clip);
            Toast.makeText(getContext(), R.string.vcode_path_copied_to_clipboard, Toast.LENGTH_SHORT).show();
        }
    }

    private void performPaste(File destinationDir) {
        File source = adapter.getClipboardFile();
        boolean isCut = adapter.isCutAction();
        FileClipboardHelper.performPaste(requireContext(), source, isCut, destinationDir, (success, src, tgt) -> {
            if (success) {
                if (isCut) {
                    adapter.setClipboardState(null, false);
                    viewModel.handleNodeMoved(src, tgt);
                } else {
                    viewModel.refreshFileTree();
                    if (viewModel.getProjectRoot() != null) {
                        WorkspaceIndex.getInstance().indexProjectIncremental(viewModel.getProjectRoot());
                    }
                }
            } else {
                viewModel.refreshFileTree();
            }
        });
    }

    private void showRenameDialog(File file) {
        UnifiedInputPresets.RenameType type = file.isDirectory()
                ? UnifiedInputPresets.RenameType.FOLDER
                : UnifiedInputPresets.RenameType.FILE;
        UnifiedInputPresets.showRename(
                getChildFragmentManager(),
                requireContext(),
                type,
                file.getName(),
                newName -> viewModel.renameNode(file, newName)
        );
    }

    private void showDeleteDialog(File file) {
        UnifiedConfirmDialog.DeleteType type = file.isDirectory()
                ? UnifiedConfirmDialog.DeleteType.FOLDER
                : UnifiedConfirmDialog.DeleteType.FILE;
        UnifiedConfirmDialog.showDelete(
                getChildFragmentManager(),
                requireContext(),
                type,
                file.getName(),
                null,
                () -> viewModel.deleteNode(file)
        );
    }

    @Override
    public void onAddFileClick(File parentDir) {
        String projectName = viewModel.getProjectName();
        if (projectName == null || projectName.isEmpty() || (viewModel.getProjectRoot() != null && projectName.equals(viewModel.getProjectRoot().getName()))) {
            projectName = ProjectRepository.getProjectName(parentDir != null ? parentDir : viewModel.getProjectRoot());
        }
        UnifiedInputPresets.showNewFile(
                getChildFragmentManager(),
                requireContext(),
                parentDir,
                projectName,
                (fileName, initialContent) -> viewModel.createFile(parentDir, fileName, initialContent)
        );
    }

    @Override
    public void onAddFolderClick(File parentDir) {
        if (parentDir == null) return;
        UnifiedInputPresets.showNewFolder(
                getChildFragmentManager(),
                requireContext(),
                viewModel.getProjectRoot(),
                viewModel.getProjectName(),
                parentDir,
                folderName -> viewModel.createDirectory(parentDir, folderName)
        );
    }

    private void showPackageManager() {
        if (viewModel != null && viewModel.getProjectRoot() != null && getContext() != null) {
            com.cocode.vcode.ide.ui.packages.PackageManagerActivity.start(getContext(), viewModel.getProjectRoot());
        }
    }

    @Override
    public void onDestroyView() {
        if (pendingJumpRunnable != null) {
            mainHandler.removeCallbacks(pendingJumpRunnable);
            pendingJumpRunnable = null;
        }
        dismissActiveContextPopup();
        if (attachedDrawerLayout != null && drawerListener != null) {
            attachedDrawerLayout.removeDrawerListener(drawerListener);
            drawerListener = null;
            attachedDrawerLayout = null;
        }
        clearClipboardState();
        super.onDestroyView();
        binding = null;
    }

    /**
     * Interface for communicating file selections to the hosting Activity.
     */
    public interface FileSelectionListener {
        void onFileSelected(FileNode fileNode);

        void onFindInFile(FileNode fileNode);
    }
}