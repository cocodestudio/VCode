package com.cocode.vcode.ide.ui.sheets.editor;

import android.annotation.SuppressLint;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.databinding.BottomSheetProblemsBinding;
import com.cocode.vcode.ide.ui.editor.EditorViewModel;
import com.cocode.vcode.ide.ui.editor.EditorViewModelFactory;
import com.cocode.vcode.ide.ui.sheets.BaseBottomSheetDialogFragment;
import com.cocode.vcode.ide.utils.FileUtils;
import com.cocode.vcode.ide.utils.FontManager;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Bottom sheet dialog listing real-time syntax errors and warnings found in the open file.
 */
public class ProblemsBottomSheet extends BaseBottomSheetDialogFragment {

    private static final String ARG_FILTER_FILE_PATH = "filter_file_path";

    private ProblemsAdapter adapter;
    private ProblemListener listener;
    private EditorViewModel viewModel;
    private BottomSheetProblemsBinding binding;

    private File filterFile;

    public void setListener(ProblemListener listener) {
        this.listener = listener;
    }

    public void setFilterFile(File file) {
        this.filterFile = file;
        if (!isStateSaved()) {
            Bundle args = getArguments() != null ? getArguments() : new Bundle();
            args.putString(ARG_FILTER_FILE_PATH, file != null ? file.getAbsolutePath() : null);
            setArguments(args);
        }
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (filterFile == null && getArguments() != null) {
            String savedPath = getArguments().getString(ARG_FILTER_FILE_PATH);
            if (savedPath != null && !savedPath.isEmpty()) {
                filterFile = new File(savedPath);
            }
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = BottomSheetProblemsBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        FontManager fm = FontManager.getInstance();
        binding.tvTitle.setTypeface(fm.getUiSemiBold(requireContext()));
        binding.tvEmptyTitle.setTypeface(fm.getUiSemiBold(requireContext()));
        binding.tvEmptySubtitle.setTypeface(fm.getUiFont(requireContext()));

        binding.rvProblems.setLayoutManager(new LinearLayoutManager(requireContext()));
        adapter = new ProblemsAdapter();
        binding.rvProblems.setAdapter(adapter);

        EditorViewModelFactory factory = new EditorViewModelFactory(requireContext());
        viewModel = new ViewModelProvider(requireActivity(), factory).get(EditorViewModel.class);

        viewModel.getProblems().observe(getViewLifecycleOwner(), problems -> {
            List<Problem> filtered = new ArrayList<>();
            if (filterFile != null) {
                List<Problem> direct = viewModel.getProblemsForFile(filterFile);
                if (!direct.isEmpty()) {
                    filtered.addAll(direct);
                } else if (problems != null) {
                    for (Problem p : problems) {
                        if (p.getFile() != null && FileUtils.isSameFile(p.getFile(), filterFile)) {
                            filtered.add(p);
                        }
                    }
                }
            } else if (problems != null) {
                filtered.addAll(problems);
            }
            String rootPath = viewModel.getProjectRoot() != null ? viewModel.getProjectRoot().getAbsolutePath() : "";
            adapter.setProblems(filtered, rootPath);
            boolean isEmpty = filtered.isEmpty();
            binding.layoutEmptyState.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
            binding.rvProblems.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
        });
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    public interface ProblemListener {
        void onProblemSelected(Problem problem);
        default void onQuickFixSelected(Problem problem) {}
        default void onQuickFixSelected(Problem problem, View anchorView) {
            onQuickFixSelected(problem);
        }
    }

    private class ProblemsAdapter extends RecyclerView.Adapter<ProblemsAdapter.ViewHolder> {
        private List<Problem> items = new ArrayList<>();
        private String projectRoot = "";

        @SuppressLint("NotifyDataSetChanged")
        void setProblems(List<Problem> newItems, String root) {
            this.items = newItems;
            this.projectRoot = root;
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            com.cocode.vcode.ide.databinding.ItemProblemBinding itemBinding =
                    com.cocode.vcode.ide.databinding.ItemProblemBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
            return new ViewHolder(itemBinding);
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            Problem item = items.get(position);

            holder.binding.tvMessage.setText(item.getMessage());
            holder.binding.tvMessage.setTypeface(FontManager.getInstance().getUiMedium(holder.itemView.getContext()));

            String fileName = item.getFile() != null ? item.getFile().getName() : "";
            String loc = fileName + ":" + item.getLine();
            if (item.getColumn() > 0) {
                loc += ":" + item.getColumn();
            }
            holder.binding.tvFilePath.setText(loc);
            holder.binding.tvFilePath.setTypeface(FontManager.getInstance().getUiMedium(holder.itemView.getContext()));

            // Severity icon and color
            android.content.Context ctx = holder.itemView.getContext();
            int iconRes;
            int colorRes;
            switch (item.getSeverity()) {
                case ERROR:
                    iconRes = com.cocode.vcode.ide.editor.ui.R.drawable.ic_error;
                    colorRes = com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_error;
                    break;
                case WARNING:
                    iconRes = com.cocode.vcode.ide.editor.ui.R.drawable.ic_triangle_exclamation;
                    colorRes = com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_warning;
                    break;
                default: // INFO
                    iconRes = com.cocode.vcode.ide.editor.ui.R.drawable.ic_info;
                    colorRes = com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_primary;
                    break;
            }
            holder.binding.ivSeverity.setImageResource(iconRes);
            holder.binding.ivSeverity.setColorFilter(
                    androidx.core.content.ContextCompat.getColor(ctx, colorRes));

            boolean hasFix = LspEditorBridge.hasCodeActionsForProblem(item, null);
            holder.binding.btnQuickFix.setVisibility(hasFix ? View.VISIBLE : View.GONE);
            if (hasFix) {
                holder.binding.btnQuickFix.setOnClickListener(v -> {
                    dismiss();
                    if (listener != null) {
                        listener.onQuickFixSelected(item, v);
                    }
                });
            } else {
                holder.binding.btnQuickFix.setOnClickListener(null);
            }

            holder.itemView.setOnClickListener(v -> {
                if (listener != null) {
                    listener.onProblemSelected(item);
                }
                dismiss();
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        class ViewHolder extends RecyclerView.ViewHolder {
            com.cocode.vcode.ide.databinding.ItemProblemBinding binding;

            ViewHolder(@NonNull com.cocode.vcode.ide.databinding.ItemProblemBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
