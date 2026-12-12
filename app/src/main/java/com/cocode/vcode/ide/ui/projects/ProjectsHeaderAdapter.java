package com.cocode.vcode.ide.ui.projects;

import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.databinding.ItemProjectsHeaderBinding;
import com.cocode.vcode.ide.ui.util.UiUtils;
import com.cocode.vcode.ide.utils.FontManager;

/**
 * Single-item header adapter for {@link ProjectsActivity} on phone layouts, allowing the
 * workspace overview card and search bar to scroll above the recycled project list without
 * wrapping the {@link RecyclerView} in a {@code NestedScrollView}.
 */
public class ProjectsHeaderAdapter extends RecyclerView.Adapter<ProjectsHeaderAdapter.HeaderViewHolder> {

    public interface Listener {
        void onSearchQueryChanged(@NonNull String query);
    }

    private final Listener listener;
    private String totalProjectsText = "0";
    private String totalCommitsText = "";
    private boolean overviewVisible = true;
    private boolean searchEmptyVisible = false;
    private boolean pendingEntranceAnimation = false;
    private String currentQuery = "";
    @Nullable
    private HeaderViewHolder activeHolder;

    public ProjectsHeaderAdapter(@NonNull Listener listener) {
        this.listener = listener;
        setHasStableIds(true);
    }

    @Override
    public long getItemId(int position) {
        return 1L;
    }

    @Override
    public int getItemViewType(int position) {
        return R.layout.item_projects_header;
    }

    @NonNull
    @Override
    public HeaderViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemProjectsHeaderBinding binding = ItemProjectsHeaderBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new HeaderViewHolder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull HeaderViewHolder holder, int position) {
        activeHolder = holder;
        holder.bind();
    }

    @Override
    public void onViewAttachedToWindow(@NonNull HeaderViewHolder holder) {
        super.onViewAttachedToWindow(holder);
        activeHolder = holder;
    }

    @Override
    public int getItemCount() {
        return 1;
    }

    public void setTotalProjectsCount(int count) {
        this.totalProjectsText = String.valueOf(count);
        if (activeHolder != null) {
            activeHolder.binding.tvTotalProjectsCount.setText(totalProjectsText);
        }
    }

    public void setTotalCommitsText(@NonNull String text) {
        this.totalCommitsText = text;
        if (activeHolder != null) {
            activeHolder.binding.tvTotalCommitsCount.setText(text);
        }
    }

    public void setOverviewVisible(boolean visible, boolean animate) {
        this.overviewVisible = visible;
        if (!visible) {
            pendingEntranceAnimation = false;
            if (activeHolder != null) {
                activeHolder.binding.cardWorkspaceOverview.setVisibility(View.GONE);
            }
            return;
        }
        if (activeHolder != null) {
            View card = activeHolder.binding.cardWorkspaceOverview;
            card.setVisibility(View.VISIBLE);
            if (animate) {
                card.setAlpha(0f);
                card.setTranslationY(80f);
                card.animate().alpha(1f).translationY(0f)
                        .setDuration(500).setStartDelay(100)
                        .setInterpolator(new OvershootInterpolator(1.2f)).start();
            } else {
                card.setAlpha(1f);
                card.setTranslationY(0f);
            }
        } else if (animate) {
            pendingEntranceAnimation = true;
        }
    }

    public void setSearchEmptyVisible(boolean visible) {
        this.searchEmptyVisible = visible;
        if (activeHolder != null) {
            activeHolder.binding.layoutSearchEmptyState.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
    }

    @NonNull
    public String getSearchQuery() {
        if (activeHolder != null) {
            return activeHolder.binding.etSearch.getText().toString();
        }
        return currentQuery;
    }

    public boolean clearSearchIfFocusedOrNonEmpty() {
        if (activeHolder == null) {
            return false;
        }
        if (activeHolder.binding.etSearch.hasFocus() || activeHolder.binding.etSearch.length() > 0) {
            activeHolder.binding.etSearch.setText("");
            activeHolder.binding.etSearch.clearFocus();
            return true;
        }
        return false;
    }

    public void focusSearch() {
        if (activeHolder != null) {
            activeHolder.binding.etSearch.requestFocus();
            UiUtils.showKeyboard(activeHolder.binding.etSearch);
        }
    }

    public final class HeaderViewHolder extends RecyclerView.ViewHolder {
        final ItemProjectsHeaderBinding binding;
        private boolean suppressWatcher = false;

        HeaderViewHolder(@NonNull ItemProjectsHeaderBinding binding) {
            super(binding.getRoot());
            this.binding = binding;

            FontManager fm = FontManager.getInstance();
            Context ctx = itemView.getContext();
            binding.tvEnvActive.setTypeface(fm.getUiMedium(ctx));
            binding.tvWorkspaceOverview.setTypeface(fm.getUiSemiBold(ctx));
            binding.tvTotalProjects.setTypeface(fm.getUiFont(ctx));
            binding.tvTotalCommitsToday.setTypeface(fm.getUiFont(ctx));
            binding.tvTotalProjectsCount.setTypeface(fm.getUiMedium(ctx));
            binding.tvTotalCommitsCount.setTypeface(fm.getUiFont(ctx));
            binding.etSearch.setTypeface(fm.getUiMedium(ctx));
            binding.tvSearchEmptyTitle.setTypeface(fm.getUiSemiBold(ctx));
            binding.tvSearchEmptyDesc.setTypeface(fm.getUiFont(ctx));

            UiUtils.setViewRounded(
                    binding.searchBarLayout,
                    UiUtils.dpToPx(itemView.getContext(), 10),
                    ContextCompat.getColor(itemView.getContext(), com.cocode.vcode.ide.editor.ui.R.color.vcode_bg_elevated));
            UiUtils.setViewRounded(
                    binding.viewMiddleLine,
                    UiUtils.dpToPx(itemView.getContext(), 990),
                    ContextCompat.getColor(itemView.getContext(), com.cocode.vcode.ide.editor.ui.R.color.vcode_bg_elevated));
            UiUtils.applyAccentToEditText(binding.etSearch);

            binding.etSearch.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    if (suppressWatcher) return;
                    currentQuery = s != null ? s.toString() : "";
                    boolean hasQuery = !currentQuery.trim().isEmpty();
                    binding.btnClearSearchInput.setVisibility(hasQuery ? View.VISIBLE : View.GONE);
                    listener.onSearchQueryChanged(currentQuery);
                }
                @Override public void afterTextChanged(Editable s) {}
            });

            binding.btnClearSearchInput.setOnClickListener(v -> binding.etSearch.setText(""));
        }

        void bind() {
            binding.tvTotalProjectsCount.setText(totalProjectsText);
            binding.tvTotalCommitsCount.setText(
                    totalCommitsText.isEmpty()
                            ? itemView.getContext().getString(R.string.vcode_empty)
                            : totalCommitsText);
            binding.layoutSearchEmptyState.setVisibility(searchEmptyVisible ? View.VISIBLE : View.GONE);
            binding.cardWorkspaceOverview.setVisibility(overviewVisible ? View.VISIBLE : View.GONE);
            if (overviewVisible && pendingEntranceAnimation) {
                pendingEntranceAnimation = false;
                binding.cardWorkspaceOverview.setAlpha(0f);
                binding.cardWorkspaceOverview.setTranslationY(80f);
                binding.cardWorkspaceOverview.animate().alpha(1f).translationY(0f)
                        .setDuration(500).setStartDelay(100)
                        .setInterpolator(new OvershootInterpolator(1.2f)).start();
            }
            if (!binding.etSearch.getText().toString().equals(currentQuery)) {
                suppressWatcher = true;
                binding.etSearch.setText(currentQuery);
                binding.etSearch.setSelection(currentQuery.length());
                suppressWatcher = false;
            }
            binding.btnClearSearchInput.setVisibility(currentQuery.trim().isEmpty() ? View.GONE : View.VISIBLE);
        }
    }
}
