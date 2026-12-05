package com.cocode.vcode.ide.ui.sheets.git;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.databinding.BottomSheetConflictResolutionBinding;
import com.cocode.vcode.ide.databinding.ItemConflictFileBinding;
import com.cocode.vcode.ide.git.core.GitRepository;
import com.cocode.vcode.ide.git.core.GitWorkspaceSyncHelper;
import com.cocode.vcode.ide.ui.sheets.BaseBottomSheetDialogFragment;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FontManager;

import java.util.ArrayList;
import java.util.List;

/**
 * Bottom sheet dialog for resolving merge, rebase, and stash-pop conflicts, syncing resolved
 * content straight into open editor buffers so conflict markers disappear without manual reloads.
 */
public class GitConflictBottomSheet extends BaseBottomSheetDialogFragment {

    private static final String TAG = "GitConflictBottomSheet";
    private static final String KEY_FILES = "conflict_files";

    private BottomSheetConflictResolutionBinding binding;
    private List<String> conflictingFiles;
    private GitRepository repository;
    private Runnable onResolved;

    public static void show(FragmentManager fm, GitRepository repository,
                            List<String> conflictingFiles, Runnable onResolved) {
        GitConflictBottomSheet sheet = new GitConflictBottomSheet();
        Bundle args = new Bundle();
        args.putStringArrayList(KEY_FILES,
                conflictingFiles != null ? new ArrayList<>(conflictingFiles) : new ArrayList<>());
        sheet.setArguments(args);
        sheet.repository = repository;
        sheet.onResolved = onResolved;
        sheet.show(fm, TAG);
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getArguments() != null) {
            conflictingFiles = getArguments().getStringArrayList(KEY_FILES);
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = BottomSheetConflictResolutionBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        applyTypefaces();
        setupFilesList();
        setupListeners();
    }

    private void applyTypefaces() {
        FontManager fm = FontManager.getInstance();
        Context ctx = requireContext();
        binding.tvConflictTitle.setTypeface(fm.getUiSemiBold(ctx));
        binding.tvConflictDesc.setTypeface(fm.getUiMedium(ctx));
        binding.tvOursTitle.setTypeface(fm.getUiSemiBold(ctx));
        binding.tvOursDesc.setTypeface(fm.getUiMedium(ctx));
        binding.tvTheirsTitle.setTypeface(fm.getUiSemiBold(ctx));
        binding.tvTheirsDesc.setTypeface(fm.getUiMedium(ctx));
        binding.tvBothTitle.setTypeface(fm.getUiSemiBold(ctx));
        binding.tvBothDesc.setTypeface(fm.getUiMedium(ctx));
        binding.tvAbortTitle.setTypeface(fm.getUiSemiBold(ctx));
        binding.tvAbortDesc.setTypeface(fm.getUiMedium(ctx));
    }

    private void setupFilesList() {
        binding.rvConflictFiles.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.rvConflictFiles.setAdapter(new FilesAdapter(conflictingFiles));
    }

    private void setupListeners() {
        binding.optionAcceptOurs.setOnClickListener(v -> resolveWith(GitRepository.ConflictStrategy.OURS));
        binding.optionAcceptTheirs.setOnClickListener(v -> resolveWith(GitRepository.ConflictStrategy.THEIRS));
        binding.optionAcceptBoth.setOnClickListener(v -> resolveWith(GitRepository.ConflictStrategy.BOTH));
        binding.optionAbortMerge.setOnClickListener(v -> abortMerge());
    }

    private void setOptionsEnabled(boolean enabled) {
        if (binding == null) return;
        binding.optionAcceptOurs.setEnabled(enabled);
        binding.optionAcceptTheirs.setEnabled(enabled);
        binding.optionAcceptBoth.setEnabled(enabled);
        binding.optionAbortMerge.setEnabled(enabled);
    }

    /**
     * Resolves all conflicting paths on disk, stages them in Git, and pushes the clean text into
     * DocumentStore, active CodeEditText views, and WorkspaceIndexService.
     */
    public static void resolveConflictsSync(@NonNull GitRepository repository,
                                            @NonNull List<String> conflictingFiles,
                                            @NonNull GitRepository.ConflictStrategy strategy) throws Exception {
        for (String path : conflictingFiles) {
            if (path == null || path.isEmpty()) continue;
            repository.resolveConflictFile(path, strategy);
        }
        GitWorkspaceSyncHelper.syncResolvedFiles(repository, conflictingFiles);
    }

    /**
     * Aborts the active merge, rebase, or stash-pop conflict on disk and resynchronizes open
     * editor buffers and the workspace symbol index.
     */
    public static void abortMergeSync(@NonNull GitRepository repository,
                                      @Nullable List<String> conflictingFiles) throws Exception {
        GitWorkspaceSyncHelper.PreMutationSnapshot pre = GitWorkspaceSyncHelper.capturePreState(repository);
        repository.abortConflictState();
        GitWorkspaceSyncHelper.syncAfterGitMutation(
                repository, repository.getRepoDir(), pre, conflictingFiles, true);
    }

    private void resolveWith(@NonNull GitRepository.ConflictStrategy strategy) {
        if (repository == null || conflictingFiles == null) {
            dismissAllowingStateLoss();
            return;
        }
        setOptionsEnabled(false);
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                resolveConflictsSync(repository, conflictingFiles, strategy);
                ExecutorProvider.getInstance().runOnMain(() -> {
                    if (isAdded()) {
                        int versionRes;
                        if (strategy == GitRepository.ConflictStrategy.OURS) {
                            versionRes = R.string.vcode_version_local;
                        } else if (strategy == GitRepository.ConflictStrategy.THEIRS) {
                            versionRes = R.string.vcode_version_remote;
                        } else {
                            versionRes = R.string.vcode_version_both;
                        }
                        String version = getString(versionRes);
                        Toast.makeText(requireContext(),
                                getString(R.string.vcode_conflicts_resolved, version),
                                Toast.LENGTH_LONG).show();
                    }
                    if (onResolved != null) onResolved.run();
                    dismissAllowingStateLoss();
                });
            } catch (Exception e) {
                ExecutorProvider.getInstance().runOnMain(() -> {
                    setOptionsEnabled(true);
                    if (isAdded()) {
                        Toast.makeText(requireContext(),
                                getString(R.string.vcode_failed_to_resolve, e.getMessage()),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void abortMerge() {
        if (repository == null) {
            dismissAllowingStateLoss();
            return;
        }
        setOptionsEnabled(false);
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                abortMergeSync(repository, conflictingFiles);
                ExecutorProvider.getInstance().runOnMain(() -> {
                    if (isAdded()) {
                        Toast.makeText(requireContext(),
                                R.string.vcode_merge_aborted_repository_restored_to,
                                Toast.LENGTH_SHORT).show();
                    }
                    if (onResolved != null) onResolved.run();
                    dismissAllowingStateLoss();
                });
            } catch (Exception e) {
                ExecutorProvider.getInstance().runOnMain(() -> {
                    setOptionsEnabled(true);
                    if (isAdded()) {
                        Toast.makeText(requireContext(),
                                getString(R.string.vcode_failed_to_abort, e.getMessage()),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    private static class FilesAdapter extends RecyclerView.Adapter<FilesAdapter.VH> {
        private final List<String> files;

        FilesAdapter(List<String> files) {
            this.files = files;
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ItemConflictFileBinding itemBinding = ItemConflictFileBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new VH(itemBinding);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int pos) {
            h.itemBinding.tvConflictFileName.setText(files.get(pos));
        }

        @Override
        public int getItemCount() {
            return files != null ? files.size() : 0;
        }

        static class VH extends RecyclerView.ViewHolder {
            final ItemConflictFileBinding itemBinding;

            VH(@NonNull ItemConflictFileBinding itemBinding) {
                super(itemBinding.getRoot());
                this.itemBinding = itemBinding;
            }
        }
    }
}
