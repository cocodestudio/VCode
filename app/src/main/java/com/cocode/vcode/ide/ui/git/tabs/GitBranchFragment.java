package com.cocode.vcode.ide.ui.git.tabs;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;

import android.widget.Toast;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.databinding.FragmentGitBranchBinding;
import com.cocode.vcode.ide.ui.git.adapters.BranchAdapter;
import com.cocode.vcode.ide.git.model.BranchItem;
import com.cocode.vcode.ide.ui.dialogs.ConfirmDialogConfig;
import com.cocode.vcode.ide.ui.git.GitViewModel;
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog;
import com.cocode.vcode.ide.ui.sheets.common.ActionItem;
import com.cocode.vcode.ide.ui.sheets.common.IconTintMode;
import com.cocode.vcode.ide.ui.sheets.common.OptionsLayoutStyle;
import com.cocode.vcode.ide.ui.sheets.common.OptionsSheetConfig;
import com.cocode.vcode.ide.ui.sheets.common.UnifiedInputPresets;
import com.cocode.vcode.ide.ui.sheets.common.UnifiedOptionsBottomSheet;
import com.cocode.vcode.ide.ui.sheets.git.GitConflictBottomSheet;
import com.cocode.vcode.ide.ui.sheets.git.GitFetchReviewBottomSheet;
import com.cocode.vcode.ide.ui.sheets.git.NewBranchBottomSheet;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.cocode.vcode.ide.utils.FontManager;

/**
 * GitBranchFragment manages the local branch list for the repository.
 * It allows users to switch branches, create new ones, and perform operations
 * like merging, renaming, and deleting branches.
 */
public class GitBranchFragment extends Fragment implements BranchAdapter.BranchListener {
    private FragmentGitBranchBinding binding;
    private GitViewModel viewModel;
    private BranchAdapter adapter;
    private BranchAdapter remoteAdapter;
    private boolean isRemoteExpanded = false;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater i, @Nullable ViewGroup c, @Nullable Bundle s) {
        binding = FragmentGitBranchBinding.inflate(i, c, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View v, @Nullable Bundle s) {
        super.onViewCreated(v, s);
        // Shared Activity-scoped ViewModel to coordinate Git state
        viewModel = new ViewModelProvider(requireActivity()).get(GitViewModel.class);

        adapter = new BranchAdapter(this);
        binding.rvBranches.setLayoutManager(new LinearLayoutManager(getContext()));
        binding.rvBranches.setAdapter(adapter);

        remoteAdapter = new BranchAdapter(this);
        binding.rvRemoteBranches.setLayoutManager(new LinearLayoutManager(getContext()));
        binding.rvRemoteBranches.setAdapter(remoteAdapter);

        setupTypefaces();
        setupListeners();
        observeData();
    }

    /**
     * Applies specialized UI fonts to labels and buttons.
     */
    private void setupTypefaces() {
        Context context = requireContext();
        binding.tvCurrentBranchLabel.setTypeface(FontManager.getInstance().getUiSemiBold(context));
        binding.tvActiveBranchPill.setTypeface(FontManager.getInstance().getUiSemiBold(context));
        binding.tvBranchesListLabel.setTypeface(FontManager.getInstance().getUiSemiBold(context));
        binding.tvRemoteBranchesLabel.setTypeface(FontManager.getInstance().getUiSemiBold(context));
        binding.tvRemoteBranchCount.setTypeface(FontManager.getInstance().getUiMedium(context));
    }

    /**
     * Initializes click listeners for creating new branches.
     */
    private void setupListeners() {
        binding.fabNewBranch.setOnClickListener(v ->
                new NewBranchBottomSheet().show(getChildFragmentManager(), "new_branch"));

        binding.layoutRemoteHeader.setOnClickListener(v -> {
            isRemoteExpanded = !isRemoteExpanded;
            if (isRemoteExpanded && remoteAdapter.getItemCount() > 0) {
                binding.rvRemoteBranches.setVisibility(View.VISIBLE);
                binding.tvNoRemoteBranches.setVisibility(View.GONE);
            } else if (isRemoteExpanded && remoteAdapter.getItemCount() == 0) {
                binding.rvRemoteBranches.setVisibility(View.GONE);
                binding.tvNoRemoteBranches.setVisibility(View.VISIBLE);
            } else {
                binding.rvRemoteBranches.setVisibility(View.GONE);
                binding.tvNoRemoteBranches.setVisibility(View.GONE);
            }
            binding.ivRemoteChevron.animate().rotation(isRemoteExpanded ? 0f : -90f).setDuration(200).start();
        });
    }

    /**
     * Connects UI observers to the ViewModel's branch-related streams.
     */
    private void observeData() {
        // Observe the current HEAD branch name for the header display
        viewModel.getCurrentBranch().observe(getViewLifecycleOwner(), branchName -> {
            if (branchName != null && !branchName.trim().isEmpty()) {
                binding.tvActiveBranchPill.setText(branchName);
            }
        });

        // Observe the list of local branches to populate the recycler view
        viewModel.getLocalBranches().observe(getViewLifecycleOwner(), branches -> {
            if (branches != null) {
                adapter.submitList(branches);
            }
        });

        viewModel.getRemoteBranches().observe(getViewLifecycleOwner(), branches -> {
            if (branches != null) {
                remoteAdapter.submitList(branches);
                binding.tvRemoteBranchCount.setText("(" + branches.size() + ")");
                if (isRemoteExpanded) {
                    if (branches.isEmpty()) {
                        binding.rvRemoteBranches.setVisibility(View.GONE);
                        binding.tvNoRemoteBranches.setVisibility(View.VISIBLE);
                    } else {
                        binding.rvRemoteBranches.setVisibility(View.VISIBLE);
                        binding.tvNoRemoteBranches.setVisibility(View.GONE);
                    }
                } else {
                    binding.rvRemoteBranches.setVisibility(View.GONE);
                    binding.tvNoRemoteBranches.setVisibility(View.GONE);
                }
            }
        });

        viewModel.getConflictEvent().observe(getViewLifecycleOwner(), conflict -> {
            if (conflict != null) {
                GitConflictBottomSheet.show(getChildFragmentManager(),
                        viewModel.getRepository(),
                        conflict.getConflictingFiles(),
                        () -> viewModel.refreshAll());
                viewModel.clearConflictEvent();
            }
        });
    }

    @Override
    public void onBranchClick(BranchItem item) {
        if (item.isRemote()) {
            viewModel.checkoutRemoteAsBranch(item.getName());
            Toast.makeText(requireContext(), getString(R.string.vcode_branch_switched_to, item.getName()), Toast.LENGTH_SHORT).show();
        } else if (!item.isActive()) {
            viewModel.checkoutBranch(item.getName());
        }
    }

    @Override
    public void onOverflowClick(BranchItem item, View anchor) {
        List<ActionItem> items = new ArrayList<>();
        Map<String, Runnable> actions = new LinkedHashMap<>();

        if (item.isRemote()) {
            items.add(new ActionItem("checkout_remote", getString(R.string.vcode_checkout_as_local), null, R.drawable.ic_code_branch, IconTintMode.DEFAULT));
            actions.put("checkout_remote", () -> {
                viewModel.checkoutRemoteAsBranch(item.getName());
                Toast.makeText(requireContext(), getString(R.string.vcode_branch_switched_to, item.getName()), Toast.LENGTH_SHORT).show();
            });

            items.add(new ActionItem("inspect_commits", getString(R.string.vcode_inspect_commits), null, R.drawable.ic_rotate_left, IconTintMode.DEFAULT));
            actions.put("inspect_commits", () -> showRemoteBranchReview(item.getName()));

            items.add(new ActionItem("diff_current", getString(R.string.vcode_diff_with_current), null, com.cocode.vcode.ide.editor.ui.R.drawable.ic_file_lines, IconTintMode.DEFAULT));
            actions.put("diff_current", () -> showRemoteBranchReview(item.getName()));

            items.add(new ActionItem("merge_remote", getString(R.string.vcode_merge_into_current), null, R.drawable.ic_code_merge, IconTintMode.DEFAULT));
            actions.put("merge_remote", () -> {
                String currentActiveHead = viewModel.getCurrentBranch().getValue();
                if (currentActiveHead == null || currentActiveHead.trim().isEmpty()) {
                    currentActiveHead = "active branch";
                }
                showMergeConfirmDialog(item.getName(), currentActiveHead);
            });
        } else {
            if (!item.isActive()) {
                items.add(new ActionItem("checkout", getString(R.string.vcode_checkout_branch), null, R.drawable.ic_right_from_bracket, IconTintMode.DEFAULT));
                actions.put("checkout", () -> viewModel.checkoutBranch(item.getName()));
            }

            if (!item.isActive() && adapter.getItemCount() > 1) {
                items.add(new ActionItem("merge_local", getString(R.string.vcode_merge_into_current), null, R.drawable.ic_code_merge, IconTintMode.DEFAULT));
                actions.put("merge_local", () -> {
                    String currentActiveHeadBranch = viewModel.getCurrentBranch().getValue();
                    if (currentActiveHeadBranch == null || currentActiveHeadBranch.trim().isEmpty()) {
                        currentActiveHeadBranch = "active head pointer";
                    }
                    showMergeConfirmDialog(item.getName(), currentActiveHeadBranch);
                });
            }

            items.add(new ActionItem("rename", getString(R.string.vcode_rename_branch), null, com.cocode.vcode.ide.editor.ui.R.drawable.ic_pen, IconTintMode.DEFAULT));
            actions.put("rename", () -> showRenameDialog(item));

            if (!item.isActive()) {
                items.add(new ActionItem("delete", getString(R.string.vcode_action_delete_branch), null, R.drawable.ic_trash, IconTintMode.ERROR, true));
                actions.put("delete", () -> showDeleteConfirm(item));
            }
        }

        OptionsSheetConfig config = new OptionsSheetConfig(
                "branch_options",
                getString(R.string.vcode_branch_options_title, item.getName()),
                null,
                OptionsLayoutStyle.LIST,
                items
        );
        UnifiedOptionsBottomSheet.newInstance(config)
                .setOnOptionSelectedListener(id -> {
                    Runnable action = actions.get(id);
                    if (action != null) action.run();
                })
                .show(getChildFragmentManager(), "BranchOptionsSheet");
    }

    private void showRemoteBranchReview(String remoteBranchName) {
        String activeLocal = viewModel.getCurrentBranch().getValue();
        if (activeLocal == null || activeLocal.isEmpty()) {
            activeLocal = "main";
        }
        GitFetchReviewBottomSheet.show(
                getChildFragmentManager(),
                viewModel.getRepository(),
                activeLocal,
                remoteBranchName,
                () -> performMerge(remoteBranchName)
        );
    }

    private void showMergeConfirmDialog(String sourceBranch, String targetBranch) {
        ConfirmDialogConfig config = new ConfirmDialogConfig(
                "merge_branch_confirm",
                getString(R.string.vcode_merge_branch),
                getString(R.string.vcode_merge_branch_confirm_desc, sourceBranch, targetBranch),
                getString(R.string.vcode_merge_btn),
                getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_action_cancel),
                false,
                R.drawable.ic_code_merge
        );
        UnifiedConfirmDialog.newInstance(config)
                .setOnConfirmListener(() -> performMerge(sourceBranch))
                .show(getChildFragmentManager(), "UnifiedConfirmDialog");
    }

    /**
     * Checks if author details are configured before performing a merge.
     * If neither GitHub credentials nor local author metadata exists, prompts with GitAuthorInfoBottomSheet.
     */
    private void performMerge(String branchName) {
        if (viewModel.shouldPromptForAuthor()) {
            UnifiedInputPresets.showGitAuthorInfo(
                    getChildFragmentManager(),
                    requireContext(),
                    "",
                    "",
                    getString(R.string.vcode_btn_save_and_continue),
                    (name, email) -> {
                        viewModel.saveLocalAuthor(name, email);
                        viewModel.mergeBranch(branchName);
                    }
            );
        } else {
            viewModel.mergeBranch(branchName);
        }
    }

    /**
     * Launches the rename dialog for a specific branch.
     */
    private void showRenameDialog(BranchItem item) {
        UnifiedInputPresets.showRename(
                getChildFragmentManager(),
                requireContext(),
                UnifiedInputPresets.RenameType.BRANCH,
                item.getName(),
                newName -> viewModel.renameBranch(item.getName(), newName)
        );
    }

    /**
     * Launches the deletion confirmation dialog for a specific branch.
     */
    private void showDeleteConfirm(BranchItem item) {
        UnifiedConfirmDialog.showDelete(
                getChildFragmentManager(),
                requireContext(),
                UnifiedConfirmDialog.DeleteType.BRANCH,
                item.getName(),
                null,
                () -> viewModel.deleteBranch(item.getName())
        );
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}