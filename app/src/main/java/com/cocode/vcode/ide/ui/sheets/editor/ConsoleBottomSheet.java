package com.cocode.vcode.ide.ui.sheets.editor;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.console.ConsoleLogEntry;
import com.cocode.vcode.ide.core.console.LiveConsoleManager;
import com.cocode.vcode.ide.databinding.BottomSheetConsoleBinding;
import com.cocode.vcode.ide.databinding.ItemConsoleLogBinding;
import com.cocode.vcode.ide.ui.sheets.BaseBottomSheetDialogFragment;
import com.cocode.vcode.ide.utils.FontManager;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Bottom sheet displaying live console logs and errors from web previews and scripts.
 */
public class ConsoleBottomSheet extends BaseBottomSheetDialogFragment {

    private BottomSheetConsoleBinding binding;
    private ConsoleAdapter adapter;
    private ConsoleLogEntry.Level filterLevel = null; // null means ALL

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = BottomSheetConsoleBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        FontManager fm = FontManager.getInstance();
        binding.tvTitle.setTypeface(fm.getUiSemiBold(requireContext()));
        binding.tvEmptyTitle.setTypeface(fm.getUiSemiBold(requireContext()));
        binding.tvEmptySubtitle.setTypeface(fm.getUiFont(requireContext()));

        LinearLayoutManager layoutManager = new LinearLayoutManager(requireContext());
        binding.rvLogs.setLayoutManager(layoutManager);
        adapter = new ConsoleAdapter(requireContext());
        binding.rvLogs.setAdapter(adapter);

        binding.btnClear.setOnClickListener(v -> LiveConsoleManager.getInstance().clearLogs());

        setupFilterTabs();

        LiveConsoleManager.getInstance().getLogs().observe(getViewLifecycleOwner(), this::updateFilteredList);
    }

    private void setupFilterTabs() {
        FontManager fm = FontManager.getInstance();
        binding.btnFilterAll.setTypeface(fm.getUiSemiBold(requireContext()));
        binding.btnFilterLog.setTypeface(fm.getUiSemiBold(requireContext()));
        binding.btnFilterInfo.setTypeface(fm.getUiSemiBold(requireContext()));
        binding.btnFilterWarn.setTypeface(fm.getUiSemiBold(requireContext()));
        binding.btnFilterError.setTypeface(fm.getUiSemiBold(requireContext()));

        binding.btnFilterAll.setOnClickListener(v -> setFilterLevel(null));
        binding.btnFilterLog.setOnClickListener(v -> setFilterLevel(ConsoleLogEntry.Level.LOG));
        binding.btnFilterInfo.setOnClickListener(v -> setFilterLevel(ConsoleLogEntry.Level.INFO));
        binding.btnFilterWarn.setOnClickListener(v -> setFilterLevel(ConsoleLogEntry.Level.WARN));
        binding.btnFilterError.setOnClickListener(v -> setFilterLevel(ConsoleLogEntry.Level.ERROR));

        updateFilterTabStyles();
    }

    private void setFilterLevel(@Nullable ConsoleLogEntry.Level level) {
        this.filterLevel = level;
        updateFilterTabStyles();
        updateFilteredList(LiveConsoleManager.getInstance().getLogs().getValue());
    }

    private void updateFilterTabStyles() {
        if (binding == null || getContext() == null) return;

        int activeBg = getThemeColor(com.google.android.material.R.attr.colorPrimaryContainer);
        int activeText = getThemeColor(com.google.android.material.R.attr.colorOnPrimaryContainer);
        int inactiveBg = android.graphics.Color.TRANSPARENT;
        int inactiveText = getThemeColor(com.google.android.material.R.attr.colorOnSurfaceVariant);

        applyTabStyle(binding.btnFilterAll, filterLevel == null, activeBg, activeText, inactiveBg, inactiveText);
        applyTabStyle(binding.btnFilterLog, filterLevel == ConsoleLogEntry.Level.LOG, activeBg, activeText, inactiveBg, inactiveText);
        applyTabStyle(binding.btnFilterInfo, filterLevel == ConsoleLogEntry.Level.INFO, activeBg, activeText, inactiveBg, inactiveText);
        applyTabStyle(binding.btnFilterWarn, filterLevel == ConsoleLogEntry.Level.WARN, activeBg, activeText, inactiveBg, inactiveText);
        applyTabStyle(binding.btnFilterError, filterLevel == ConsoleLogEntry.Level.ERROR, activeBg, activeText, inactiveBg, inactiveText);
    }

    private void applyTabStyle(com.google.android.material.button.MaterialButton button, boolean isActive,
                               int activeBg, int activeText, int inactiveBg, int inactiveText) {
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(isActive ? activeBg : inactiveBg));
        button.setTextColor(isActive ? activeText : inactiveText);
    }

    private int getThemeColor(int attr) {
        android.util.TypedValue typedValue = new android.util.TypedValue();
        if (requireContext().getTheme().resolveAttribute(attr, typedValue, true)) {
            return typedValue.data;
        }
        return android.graphics.Color.TRANSPARENT;
    }

    private void updateFilteredList(List<ConsoleLogEntry> allLogs) {
        if (binding == null) return;
        List<ConsoleLogEntry> filtered = new ArrayList<>();
        if (allLogs != null) {
            for (ConsoleLogEntry entry : allLogs) {
                if (filterLevel == null || entry.getLevel() == filterLevel) {
                    filtered.add(entry);
                }
            }
        }

        adapter.setEntries(filtered);
        boolean isEmpty = filtered.isEmpty();
        binding.layoutEmptyState.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        binding.rvLogs.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
        binding.tvLogCount.setText(String.valueOf(filtered.size()));

        if (!isEmpty) {
            binding.rvLogs.post(() -> {
                if (binding != null) {
                    binding.rvLogs.scrollToPosition(filtered.size() - 1);
                }
            });
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    private static class ConsoleAdapter extends RecyclerView.Adapter<ConsoleAdapter.ViewHolder> {

        private final Context context;
        private final SimpleDateFormat dateFormat = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
        private List<ConsoleLogEntry> items = new ArrayList<>();

        ConsoleAdapter(Context context) {
            this.context = context;
        }

        @SuppressLint("NotifyDataSetChanged")
        void setEntries(List<ConsoleLogEntry> newItems) {
            this.items = newItems != null ? newItems : new ArrayList<>();
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ItemConsoleLogBinding itemBinding = ItemConsoleLogBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new ViewHolder(itemBinding);
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            ConsoleLogEntry entry = items.get(position);

            holder.binding.tvMessage.setText(entry.getMessage());
            holder.binding.tvMessage.setTypeface(FontManager.getInstance().getCodeFont(context));

            holder.binding.tvTimestamp.setText(dateFormat.format(new Date(entry.getTimestamp())));
            holder.binding.tvSource.setText(entry.getSource());
            holder.binding.tvSource.setVisibility(entry.getSource().isEmpty() ? View.GONE : View.VISIBLE);

            int colorRes;
            String levelText;
            switch (entry.getLevel()) {
                case ERROR:
                    levelText = "ERR";
                    colorRes = com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_error;
                    break;
                case WARN:
                    levelText = "WRN";
                    colorRes = com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_warning;
                    break;
                case INFO:
                    levelText = "INFO";
                    colorRes = com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_secondary;
                    break;
                case LOG:
                default:
                    levelText = "LOG";
                    colorRes = com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_primary;
                    break;
            }

            int color = ContextCompat.getColor(context, colorRes);
            holder.binding.tvLevelBadge.setText(levelText);
            holder.binding.tvLevelBadge.setTextColor(color);

            holder.itemView.setOnClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("Console Log", entry.getMessage()));
                    Toast.makeText(context, R.string.vcode_copied, Toast.LENGTH_SHORT).show();
                }
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static class ViewHolder extends RecyclerView.ViewHolder {
            final ItemConsoleLogBinding binding;

            ViewHolder(@NonNull ItemConsoleLogBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
