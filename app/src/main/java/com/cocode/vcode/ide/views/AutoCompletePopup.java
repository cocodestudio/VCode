package com.cocode.vcode.ide.views;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.PopupWindow;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.model.CompletionItem;
import com.cocode.vcode.ide.databinding.ItemAutocompleteSuggestionBinding;
import com.cocode.vcode.ide.utils.FileIconHelper;
import com.cocode.vcode.ide.utils.FontManager;
import com.cocode.vcode.ide.utils.UiUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * Custom completion suggestion overlay for the editor view.
 * Uses a lightweight, non-focusable PopupWindow wrapping a RecyclerView to display
 * context-aware code completions without stealing key events from the soft keyboard.
 *
 * <p>Supports keyboard navigation via moveSelection() and getSelectedItem().
 */
public class AutoCompletePopup {

    private static final int WIDTH_DP = 280;
    private static final int MAX_VISIBLE_ITEMS = 4;
    private static final int ITEM_HEIGHT_DP = 38;

    private final Context context;
    private final PopupWindow popupWindow;
    private final AutoCompleteAdapter adapter;
    private final RecyclerView recyclerView;
    private int selectedIndex = 0;

    public AutoCompletePopup(Context context) {
        this.context = context;
        this.adapter = new AutoCompleteAdapter();

        recyclerView = new RecyclerView(context);
        recyclerView.setLayoutManager(new LinearLayoutManager(context));
        recyclerView.setAdapter(adapter);
        recyclerView.setBackground(ContextCompat.getDrawable(context, R.drawable.vcode_bg_autocomplete_popup));
        recyclerView.setOverScrollMode(View.OVER_SCROLL_NEVER);

        popupWindow = new PopupWindow(recyclerView,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                false);
        popupWindow.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popupWindow.setOutsideTouchable(false);
        popupWindow.setFocusable(false);
        popupWindow.setElevation(8f);
        popupWindow.setAnimationStyle(R.style.VCodePopupMenuAnimation);
    }

    /**
     * Shows or updates the popup adjacent to the cursor. If already showing, smoothly
     * updates position and content without re-creating the window (prevents flicker).
     */
    public void show(List<CompletionItem> items, View editorView, int cursorOffset) {
        if (items == null || items.isEmpty()) {
            dismiss();
            return;
        }

        // Reset selection to top when new items arrive
        selectedIndex = 0;
        adapter.setItems(items);
        adapter.setSelectedIndex(selectedIndex);

        int screenWidth = context.getResources().getDisplayMetrics().widthPixels;
        int maxWidth = context.getResources().getDimensionPixelSize(R.dimen.dialog_max_width);
        int targetMaxWidth = Math.min((int) (screenWidth * 0.92f), maxWidth);
        int popupWidth = Math.min(UiUtils.dpToPx(context, WIDTH_DP), targetMaxWidth);
        popupWindow.setWidth(popupWidth);

        int itemCount = Math.min(items.size(), MAX_VISIBLE_ITEMS);
        int estimatedHeight = itemCount * UiUtils.dpToPx(context, ITEM_HEIGHT_DP);

        popupWindow.setHeight(estimatedHeight);

        // getCursorScreenCoords() returns window-absolute coordinates including scroll and padding.
        int windowX = 0;
        int windowYTop = 0;
        int windowYBottom = 0;

        if (editorView instanceof CodeEditText) {
            CodeEditText codeEditor = (CodeEditText) editorView;
            int[] coords = codeEditor.getCursorScreenCoords(cursorOffset);
            windowX = coords[0];
            windowYTop = coords[1];
            windowYBottom = coords[2];
        }

        int x = windowX;

        android.graphics.Rect visibleFrame = new android.graphics.Rect();
        editorView.getWindowVisibleDisplayFrame(visibleFrame);

        int yBelow = windowYBottom + UiUtils.dpToPx(context, 4);
        int yAbove = windowYTop - estimatedHeight - UiUtils.dpToPx(context, 4);

        int y;
        if (yBelow + estimatedHeight > visibleFrame.bottom) {
            y = Math.max(visibleFrame.top, yAbove);
        } else {
            y = yBelow;
        }

        if (x + popupWidth > screenWidth) {
            x = screenWidth - popupWidth - UiUtils.dpToPx(context, 8);
        }
        x = Math.max(0, x);

        if (popupWindow.isShowing()) {
            popupWindow.update(x, y, popupWidth, estimatedHeight);
        } else {
            popupWindow.showAtLocation(editorView, Gravity.NO_GRAVITY, x, y);
        }
    }

    /**
     * Appends deferred (Tier 2) project completion items to the active popup
     * without resetting the user's scroll position or selected index.
     *
     * @param newItems completion items to append
     */
    public void appendItems(List<CompletionItem> newItems) {
        if (newItems == null || newItems.isEmpty() || !popupWindow.isShowing()) {
            return;
        }
        int oldCount = adapter.getItemCount();
        adapter.appendUniqueItems(newItems);
        int newCount = adapter.getItemCount();
        if (newCount > oldCount && newCount <= MAX_VISIBLE_ITEMS) {
            int estimatedHeight = newCount * UiUtils.dpToPx(context, ITEM_HEIGHT_DP);
            popupWindow.setHeight(estimatedHeight);
        }
    }

    public void dismiss() {
        if (popupWindow.isShowing()) {
            popupWindow.dismiss();
        }
        selectedIndex = 0;
    }

    public boolean isShowing() {
        return popupWindow.isShowing();
    }

    /**
     * Moves the keyboard selection highlight up or down.
     *
     * @param direction +1 for down, -1 for up
     */
    public void moveSelection(int direction) {
        int count = adapter.getItemCount();
        if (count == 0) return;
        int newIndex = selectedIndex + direction;
        if (newIndex < 0) newIndex = 0;
        if (newIndex >= count) newIndex = count - 1;
        if (newIndex != selectedIndex) {
            selectedIndex = newIndex;
            adapter.setSelectedIndex(selectedIndex);
            recyclerView.scrollToPosition(selectedIndex);
        }
    }

    /**
     * Returns the currently keyboard-selected item, or the first item if none selected.
     */
    public CompletionItem getSelectedItem() {
        return adapter.getItemAt(selectedIndex);
    }

    public void setOnItemSelectedListener(OnItemSelectedListener listener) {
        adapter.setListener(listener);
    }

    public interface OnItemSelectedListener {
        void onItemSelected(CompletionItem item);
    }

    /**
     * Internal adapter linking completion items to RecyclerView rows.
     */
    private class AutoCompleteAdapter extends RecyclerView.Adapter<AutoCompleteAdapter.ViewHolder> {

        private final int colorPrimary;
        private final int colorSecondary;
        private final int colorSuccess;
        private final int colorWarning;
        private final int colorJson;
        private final int colorTextSecondary;
        private final Typeface uiFont, uiFontBold, codeFont;
        private List<CompletionItem> items = new ArrayList<>();
        private OnItemSelectedListener listener;
        private int highlightedIndex = 0;

        AutoCompleteAdapter() {
            colorPrimary = ContextCompat.getColor(context, R.color.vcode_accent_primary);
            colorSecondary = ContextCompat.getColor(context, R.color.vcode_accent_secondary);
            colorSuccess = ContextCompat.getColor(context, R.color.vcode_accent_success);
            colorWarning = ContextCompat.getColor(context, R.color.vcode_accent_warning);
            colorJson = ContextCompat.getColor(context, R.color.vcode_accent_json);
            colorTextSecondary = ContextCompat.getColor(context, R.color.vcode_text_secondary);
            int colorTextPrimary = ContextCompat.getColor(context, R.color.vcode_text_primary);
            uiFont = FontManager.getInstance().getUiFont(context);
            uiFontBold = Typeface.create(uiFont, Typeface.BOLD);
            codeFont = FontManager.getInstance().getCodeFont(context);
        }

        @SuppressLint("NotifyDataSetChanged")
        void setItems(List<CompletionItem> items) {
            this.items = items != null ? new ArrayList<>(items) : new ArrayList<>();
            notifyDataSetChanged();
        }

        void appendUniqueItems(List<CompletionItem> newItems) {
            if (newItems == null || newItems.isEmpty()) return;
            java.util.Set<String> existingLabels = new java.util.HashSet<>();
            for (CompletionItem item : items) {
                if (item != null && item.getLabel() != null) {
                    existingLabels.add(item.getLabel());
                }
            }
            int startPos = items.size();
            List<CompletionItem> toAdd = new ArrayList<>();
            for (CompletionItem item : newItems) {
                if (item != null && item.getLabel() != null && !existingLabels.contains(item.getLabel())) {
                    toAdd.add(item);
                    existingLabels.add(item.getLabel());
                }
            }
            if (!toAdd.isEmpty()) {
                items.addAll(toAdd);
                notifyItemRangeInserted(startPos, toAdd.size());
            }
        }

        void setListener(OnItemSelectedListener l) {
            this.listener = l;
        }

        @SuppressLint("NotifyDataSetChanged")
        void setSelectedIndex(int index) {
            this.highlightedIndex = index;
            notifyDataSetChanged();
        }

        CompletionItem getItemAt(int index) {
            if (index >= 0 && index < items.size()) return items.get(index);
            return items.isEmpty() ? null : items.get(0);
        }

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ItemAutocompleteSuggestionBinding binding = ItemAutocompleteSuggestionBinding.inflate(
                    android.view.LayoutInflater.from(context), parent, false);
            return new ViewHolder(binding);
        }

        @SuppressLint("SetTextI18n")
        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            CompletionItem item = items.get(position);

            if (item.getIconDrawable() != null) {
                holder.binding.tvTypeBadge.setVisibility(View.GONE);
                holder.binding.ivTypeIcon.setVisibility(View.VISIBLE);
                holder.binding.ivTypeIcon.setImageDrawable(item.getIconDrawable());
                if (item.getCustomColor() != 0) {
                    holder.binding.ivTypeIcon.setColorFilter(item.getCustomColor(), PorterDuff.Mode.SRC_IN);
                } else {
                    holder.binding.ivTypeIcon.clearColorFilter();
                }
            } else if (item.getType() == CompletionItem.Type.FILE || item.getType() == CompletionItem.Type.FOLDER) {
                holder.binding.tvTypeBadge.setVisibility(View.GONE);
                holder.binding.ivTypeIcon.setVisibility(View.VISIBLE);

                if (item.getType() == CompletionItem.Type.FOLDER) {
                    holder.binding.ivTypeIcon.setImageResource(R.drawable.ic_folder);
                    int folderColor = item.getCustomColor() != 0 ? item.getCustomColor() : colorPrimary;
                    holder.binding.ivTypeIcon.setColorFilter(folderColor, PorterDuff.Mode.SRC_IN);
                } else {
                    FileIconHelper.setFileIconAndColor(holder.binding.ivTypeIcon, item.getLabel());
                    if (item.getCustomColor() != 0) {
                        holder.binding.ivTypeIcon.setColorFilter(item.getCustomColor(), PorterDuff.Mode.SRC_IN);
                    }
                }
            } else {
                holder.binding.ivTypeIcon.setVisibility(View.GONE);
                holder.binding.tvTypeBadge.setVisibility(View.VISIBLE);
                GradientDrawable badgeBg = (GradientDrawable) holder.binding.tvTypeBadge.getBackground().mutate();
                if (badgeBg != null) {
                    int badgeColor = item.getCustomColor() != 0 ? item.getCustomColor() : getBadgeColor(item.getType());
                    badgeBg.setColor(badgeColor);
                }
                holder.binding.tvTypeBadge.setText(getBadgeLetter(item.getType()));
                holder.binding.tvTypeBadge.setTypeface(uiFontBold);
            }

            String labelText = item.getLabel();
            if (labelText != null && labelText.length() > 24) {
                holder.binding.tvLabel.setText(labelText.substring(0, 24) + "\u2026");
            } else {
                holder.binding.tvLabel.setText(labelText != null ? labelText : "");
            }
            holder.binding.tvLabel.setTypeface(codeFont, position == highlightedIndex ? Typeface.BOLD : Typeface.NORMAL);

            holder.binding.tvDetail.setText(item.getDetail() != null ? item.getDetail() : "");
            holder.binding.tvDetail.setTypeface(uiFont);

            holder.itemView.setOnClickListener(v -> {
                if (listener != null) {
                    dismiss();
                    listener.onItemSelected(item);
                }
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        private int getBadgeColor(CompletionItem.Type type) {
            if (type == null) return colorTextSecondary;
            switch (type) {
                case TAG:
                case BUILTIN:
                case FOLDER:
                    return colorPrimary;
                case ATTRIBUTE:
                case CSS_PROPERTY:
                    return colorSecondary;
                case VALUE:
                case CSS_VALUE:
                case FUNCTION:
                    return colorSuccess;
                case KEYWORD:
                    return colorWarning;
                case SNIPPET:
                case JSON_KEY:
                    return colorJson;
                default:
                    return colorTextSecondary;
            }
        }

        private String getBadgeLetter(CompletionItem.Type type) {
            if (type == null) return "?";
            switch (type) {
                case TAG:
                    return "T";
                case ATTRIBUTE:
                    return "A";
                case VALUE:
                case CSS_VALUE:
                    return "V";
                case CSS_PROPERTY:
                    return "P";
                case KEYWORD:
                    return "K";
                case FUNCTION:
                    return "F";
                case BUILTIN:
                    return "B";
                case SNIPPET:
                    return "S";
                case JSON_KEY:
                    return "J";
                default:
                    return "?";
            }
        }

        class ViewHolder extends RecyclerView.ViewHolder {
            final ItemAutocompleteSuggestionBinding binding;

            ViewHolder(ItemAutocompleteSuggestionBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}