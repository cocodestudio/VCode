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
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.databinding.ItemAutocompleteSuggestionBinding;
import com.cocode.vcode.ide.databinding.PopupAutocompleteBinding;
import com.cocode.vcode.ide.views.util.ViewIconHelper;
import com.cocode.vcode.ide.utils.FontManager;
import com.cocode.vcode.ide.views.util.ViewDisplayUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Custom completion suggestion overlay for the editor view.
 * Uses a lightweight, non-focusable PopupWindow wrapping a RecyclerView and a live
 * documentation preview card to display context-aware code completions and symbol
 * JSDoc/MDN references without stealing soft keyboard focus.
 *
 * <p>Supports keyboard navigation via moveSelection() and getSelectedItem().
 */
public class AutoCompletePopup {

    private static final int WIDTH_DP = 280;
    private static final int MAX_VISIBLE_ITEMS = 4;
    private static final int ITEM_HEIGHT_DP = 38;

    private final Context context;
    private final PopupWindow popupWindow;
    private final PopupWindow.OnDismissListener dismissListener;
    private final AutoCompleteAdapter adapter;
    private final PopupAutocompleteBinding binding;
    private int selectedIndex = 0;
    private View activeEditorView;
    private int activeCursorOffset;
    private int lastPopupX;
    private int lastPopupY;
    private List<CompletionItem> baseItems = new ArrayList<>();
    private int initialShowCursorOffset = 0;
    private String initialPrefix = "";

    @VisibleForTesting
    protected AutoCompletePopup() {
        this.context = null;
        this.popupWindow = null;
        this.dismissListener = () -> {};
        this.adapter = null;
        this.binding = null;
    }

    public AutoCompletePopup(Context context) {
        this.context = context;
        this.adapter = new AutoCompleteAdapter();
        this.binding = PopupAutocompleteBinding.inflate(android.view.LayoutInflater.from(context));

        binding.rvSuggestions.setLayoutManager(new LinearLayoutManager(context));
        binding.rvSuggestions.setAdapter(adapter);
        binding.rvSuggestions.setOverScrollMode(View.OVER_SCROLL_NEVER);

        Typeface uiFont = FontManager.getInstance().getUiFont(context);
        binding.tvDocContent.setTypeface(uiFont);

        this.dismissListener = () -> {
            activeEditorView = null;
            selectedIndex = 0;
        };

        popupWindow = new PopupWindow(binding.getRoot(),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                false);
        popupWindow.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popupWindow.setOutsideTouchable(false);
        popupWindow.setFocusable(false);
        popupWindow.setElevation(8f);
        // Instant dismissal without window exit animation prevents Vulkan/HWUI RenderThread race conditions
        popupWindow.setAnimationStyle(0);
        popupWindow.setOnDismissListener(dismissListener);
    }

    @NonNull
    public PopupWindow.OnDismissListener getDismissListener() {
        return dismissListener;
    }

    @Nullable
    public View getActiveEditorView() {
        return activeEditorView;
    }

    @NonNull
    public PopupWindow getPopupWindow() {
        return popupWindow;
    }

    public PopupAutocompleteBinding getBinding() {
        return binding;
    }

    /**
     * Shows or updates the popup adjacent to the cursor. If already showing, smoothly
     * updates position and content without re-creating the window (prevents flicker).
     */
    public void show(List<CompletionItem> items, View editorView, int cursorOffset) {
        this.activeEditorView = editorView;
        this.activeCursorOffset = cursorOffset;
        this.initialShowCursorOffset = cursorOffset;
        if (editorView instanceof CodeEditText) {
            this.initialPrefix = ((CodeEditText) editorView).getWordBeforeCursor();
        } else {
            this.initialPrefix = "";
        }

        if (items == null || items.isEmpty()) {
            this.baseItems = new ArrayList<>();
            dismiss();
            return;
        }

        // Cache base items for instantaneous in-memory fuzzy filtering on subsequent keystrokes
        this.baseItems = new ArrayList<>();
        for (CompletionItem item : items) {
            if (item != null) {
                if (item.getInitialReplaceLength() < 0 && item.getReplaceLength() >= 0) {
                    item.setInitialReplaceLength(item.getReplaceLength());
                }
                if (item.getInitialSortScore() < 0 && item.getSortScore() >= 0) {
                    item.setInitialSortScore(item.getSortScore());
                }
                this.baseItems.add(item);
            }
        }
        selectedIndex = 0;
        adapter.setItems(items);
        adapter.setSelectedIndex(selectedIndex);

        updateDocPreview(adapter.getItemAt(selectedIndex));
        repositionPopup(editorView, cursorOffset);
    }

    public void show(List<CompletionItem> items, View editorView, int cursorOffset, @Nullable String prefix) {
        show(items, editorView, cursorOffset);
        if (prefix != null) {
            this.initialPrefix = prefix;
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
        for (CompletionItem item : newItems) {
            if (item != null && item.getLabel() != null) {
                boolean found = false;
                for (CompletionItem existing : baseItems) {
                    if (existing != null && item.getLabel().equals(existing.getLabel())) {
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    if (item.getInitialReplaceLength() < 0 && item.getReplaceLength() >= 0) {
                        item.setInitialReplaceLength(item.getReplaceLength());
                    }
                    if (item.getInitialSortScore() < 0 && item.getSortScore() >= 0) {
                        item.setInitialSortScore(item.getSortScore());
                    }
                    baseItems.add(item);
                }
            }
        }
        adapter.appendUniqueItems(newItems);
        if (activeEditorView != null) {
            repositionPopup(activeEditorView, activeCursorOffset);
        }
    }

    /**
     * Filters and ranks candidate items against the current word prefix in memory.
     * Preserves proximity tier boost, updates replaceLength according to regression guardrails,
     * and sorts deterministically.
     */
    @NonNull
    public static List<CompletionItem> filterAndRankItems(@NonNull List<CompletionItem> sourceItems,
                                                         @Nullable String currentPrefix,
                                                         int currentCursorOffset,
                                                         int initialShowCursorOffset) {
        return filterAndRankItems(sourceItems, currentPrefix, null, currentCursorOffset, initialShowCursorOffset);
    }

    /**
     * Filters and ranks candidate items with bidirectional delta calculation based on initialPrefix.
     */
    @NonNull
    public static List<CompletionItem> filterAndRankItems(@NonNull List<CompletionItem> sourceItems,
                                                         @Nullable String currentPrefix,
                                                         @Nullable String initialPrefix,
                                                         int currentCursorOffset,
                                                         int initialShowCursorOffset) {
        if (sourceItems.isEmpty()) {
            return Collections.emptyList();
        }
        for (CompletionItem item : sourceItems) {
            if (item != null) {
                if (item.getInitialReplaceLength() < 0 && item.getReplaceLength() >= 0) {
                    item.setInitialReplaceLength(item.getReplaceLength());
                }
                if (item.getInitialSortScore() < 0 && item.getSortScore() >= 0) {
                    item.setInitialSortScore(item.getSortScore());
                }
            }
        }
        int prefixLen = currentPrefix != null ? currentPrefix.length() : 0;
        int delta;
        if (initialPrefix != null) {
            delta = prefixLen - initialPrefix.length();
        } else {
            delta = currentCursorOffset - initialShowCursorOffset;
        }
        List<CompletionItem> filtered;

        if (currentPrefix == null || currentPrefix.isEmpty()) {
            filtered = new ArrayList<>();
            for (CompletionItem item : sourceItems) {
                if (item == null) continue;
                updateItemReplaceLength(item, 0, delta);
                int baseScore = item.getInitialSortScore() >= 0 ? item.getInitialSortScore() : 0;
                item.setSortScore(baseScore + item.getProximityBoost());
                filtered.add(item);
            }
            Collections.sort(filtered, (a, b) -> {
                int scoreDiff = b.getSortScore() - a.getSortScore();
                if (scoreDiff != 0) return scoreDiff;
                int boostDiff = b.getProximityBoost() - a.getProximityBoost();
                if (boostDiff != 0) return boostDiff;
                return b.getTypePriority() - a.getTypePriority();
            });
            if (filtered.size() > 35) {
                filtered = filtered.subList(0, 35);
            }
        } else {
            String lowerPrefix = currentPrefix.toLowerCase(Locale.ROOT);
            filtered = new ArrayList<>();
            for (CompletionItem item : sourceItems) {
                if (item == null || item.getLabel() == null) continue;
                if ("Word".equals(item.getDetail()) && item.getLabel().equalsIgnoreCase(currentPrefix)) {
                    continue;
                }
                String label = item.getLabel();
                String filterText = item.getFilterText();
                int score = AutoCompleteEngine.computeFuzzyScore(label, lowerPrefix);
                if (filterText != null && !filterText.isEmpty()) {
                    int filterScore = AutoCompleteEngine.computeFuzzyScore(filterText, lowerPrefix);
                    if (filterScore > score) {
                        score = filterScore;
                    }
                }
                // Normalize HTML/XML tag matching (e.g. <h2 vs h2)
                if (score == 0 && (lowerPrefix.startsWith("<") || label.startsWith("<"))) {
                    String cleanPrefix = lowerPrefix.startsWith("<") ? lowerPrefix.substring(1) : lowerPrefix;
                    String cleanLabel = label.startsWith("<")
                            ? (label.endsWith(">") ? label.substring(1, label.length() - 1) : label.substring(1))
                            : label;
                    score = AutoCompleteEngine.computeFuzzyScore(cleanLabel, cleanPrefix);
                    if (filterText != null && !filterText.isEmpty()) {
                        String cleanFilter = filterText.startsWith("<") ? filterText.substring(1) : filterText;
                        int s2 = AutoCompleteEngine.computeFuzzyScore(cleanFilter, cleanPrefix);
                        if (s2 > score) score = s2;
                    }
                }
                if (score > 0) {
                    updateItemReplaceLength(item, prefixLen, delta);
                    int totalScore = score + item.getProximityBoost();
                    item.setSortScore(totalScore);
                    filtered.add(item);
                }
            }
            Collections.sort(filtered, (a, b) -> {
                int scoreDiff = b.getSortScore() - a.getSortScore();
                if (scoreDiff != 0) return scoreDiff;
                int boostDiff = b.getProximityBoost() - a.getProximityBoost();
                if (boostDiff != 0) return boostDiff;
                return b.getTypePriority() - a.getTypePriority();
            });
            if (filtered.size() > 35) {
                filtered = filtered.subList(0, 35);
            }
        }
        return filtered;
    }

    private static void updateItemReplaceLength(@NonNull CompletionItem item, int prefixLen, int delta) {
        if (item.isSnippetChoice()) {
            // REGRESSION GUARD: Do NOT overwrite replaceLength on snippet choice items
            return;
        }
        if (item.getReplaceAfterLength() > 0
                || (item.getAdditionalTextEdits() != null && !item.getAdditionalTextEdits().isEmpty())) {
            // Explicit full-range edit or custom replaceAfterLength: adjust for ALL delta (grew, same, or backspaced)
            int initLen = Math.max(0, item.getInitialReplaceLength());
            item.setReplaceLength(Math.max(0, initLen + delta));
        } else if (item.getInsertText() != null && item.getInsertText().startsWith("<") && item.getInitialReplaceLength() > 0) {
            // HTML/XML tag snippet starting with '<' (e.g. <h2>$0</h2> replacing <h2): adjust initial replace length with delta
            int initLen = Math.max(0, item.getInitialReplaceLength());
            item.setReplaceLength(Math.max(0, initLen + delta));
        } else if (hasLeadingDelimiterReplace(item, prefixLen)) {
            int initLen = Math.max(0, item.getInitialReplaceLength());
            item.setReplaceLength(Math.max(0, initLen + delta));
        } else {
            // Standard identifier / member completion: update replacement length to match prefix length
            item.setReplaceLength(prefixLen);
        }
    }

    private static boolean hasLeadingDelimiterReplace(@NonNull CompletionItem item, int prefixLen) {
        if (item.getInitialReplaceLength() <= prefixLen) {
            return false;
        }
        String insert = item.getEffectiveInsertText();
        if (insert == null || insert.isEmpty()) {
            return false;
        }
        char first = insert.charAt(0);
        return first == '.' || first == '#' || first == '@' || first == '&' || first == '<';
    }

    /**
     * Immediately re-filters and re-ranks currently displayed suggestions in memory
     * on the UI thread using fuzzy matching against {@code currentPrefix}.
     * Returns true if suggestions remain visible, or false if dismissed due to no matches.
     */
    public boolean filterAndRank(String currentPrefix) {
        return filterAndRank(currentPrefix, activeCursorOffset);
    }

    public boolean filterAndRank(String currentPrefix, int cursorOffset) {
        if (!isShowing() || baseItems == null || baseItems.isEmpty()) {
            return false;
        }
        this.activeCursorOffset = cursorOffset;
        List<CompletionItem> filtered = filterAndRankItems(baseItems, currentPrefix, initialPrefix, cursorOffset, initialShowCursorOffset);

        if (filtered.isEmpty()) {
            // Case B: 0 matches in cached list from shorter prefix.
            // Do NOT call dismiss() here! Keep the popup active while the authoritative
            // LSP/background query fetches the full completion list for the extended prefix.
            return false;
        }

        selectedIndex = 0;
        adapter.setItems(filtered);
        adapter.setSelectedIndex(selectedIndex);
        updateDocPreview(adapter.getItemAt(selectedIndex));
        repositionPopup(activeEditorView, activeCursorOffset);
        return true;
    }

    @NonNull
    public List<CompletionItem> getBaseItems() {
        return Collections.unmodifiableList(baseItems);
    }

    public int getBaseItemCount() {
        return baseItems != null ? baseItems.size() : 0;
    }

    public String getInitialPrefix() {
        return initialPrefix != null ? initialPrefix : "";
    }

    public int getInitialShowCursorOffset() {
        return initialShowCursorOffset;
    }

    public void dismiss() {
        if (popupWindow.isShowing()) {
            popupWindow.dismiss();
        }
        selectedIndex = 0;
        activeEditorView = null;
        initialPrefix = "";
        initialShowCursorOffset = 0;
        if (baseItems != null) {
            baseItems.clear();
        }
    }

    public boolean isShowing() {
        return popupWindow.isShowing();
    }

    public int getLastPopupX() {
        return lastPopupX;
    }

    public int getLastPopupY() {
        return lastPopupY;
    }

    /**
     * Recalculates cursor screen coordinates and updates the floating suggestion window
     * when font metrics, word wrapping, or layout geometry change.
     */
    public void updatePosition() {
        if (!isShowing() || activeEditorView == null) {
            return;
        }
        int offset = activeCursorOffset;
        if (activeEditorView instanceof CodeEditText) {
            int docLen = ((CodeEditText) activeEditorView).getContent().totalLength();
            offset = Math.max(0, Math.min(offset, docLen));
        }
        repositionPopup(activeEditorView, offset);
    }

    /**
     * Moves the keyboard selection highlight up or down and updates the live doc preview.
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
            binding.rvSuggestions.scrollToPosition(selectedIndex);
            updateDocPreview(adapter.getItemAt(selectedIndex));
            if (popupWindow.isShowing() && activeEditorView != null) {
                repositionPopup(activeEditorView, activeCursorOffset);
            }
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

    /**
     * Updates the preview strip with the selected item's documentation, or hides it
     * if no documentation is attached. Reuses the pre-allocated TextView for zero allocation.
     */
    private void updateDocPreview(@Nullable CompletionItem item) {
        if (item == null) {
            binding.layoutDocPreview.setVisibility(View.GONE);
            return;
        }
        String doc = item.getDocumentation();
        if (doc != null && !doc.trim().isEmpty()) {
            binding.tvDocContent.setText(ViewDisplayUtils.parseMarkdownToSpanned(context, doc.trim()));
            binding.layoutDocPreview.setVisibility(View.VISIBLE);
        } else {
            binding.layoutDocPreview.setVisibility(View.GONE);
        }
    }

    /**
     * Calculates optimal popup width, item list height, doc preview card height,
     * and screen position, clamping to the visible display frame (soft keyboard awareness).
     */
    private void repositionPopup(View editorView, int cursorOffset) {
        if (adapter.getItemCount() == 0 || editorView == null) {
            return;
        }

        int screenWidth = context.getResources().getDisplayMetrics().widthPixels;
        int maxWidth = context.getResources().getDimensionPixelSize(R.dimen.dialog_max_width);
        int targetMaxWidth = Math.min((int) (screenWidth * 0.92f), maxWidth);
        int popupWidth = Math.min(ViewDisplayUtils.dpToPx(context, WIDTH_DP), targetMaxWidth);
        popupWindow.setWidth(popupWidth);

        int itemCount = Math.min(adapter.getItemCount(), MAX_VISIBLE_ITEMS);
        int listHeight = itemCount * ViewDisplayUtils.dpToPx(context, ITEM_HEIGHT_DP);
        ViewGroup.LayoutParams rvLp = binding.rvSuggestions.getLayoutParams();
        if (rvLp != null) {
            rvLp.height = listHeight;
            binding.rvSuggestions.setLayoutParams(rvLp);
        }

        int docPreviewHeight = 0;
        if (binding.layoutDocPreview.getVisibility() == View.VISIBLE) {
            binding.layoutDocPreview.measure(
                    View.MeasureSpec.makeMeasureSpec(popupWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            docPreviewHeight = binding.layoutDocPreview.getMeasuredHeight();
        }

        int estimatedHeight = listHeight + docPreviewHeight;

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

        int yBelow = windowYBottom + ViewDisplayUtils.dpToPx(context, 4);
        int yAbove = windowYTop - estimatedHeight - ViewDisplayUtils.dpToPx(context, 4);

        int y;
        if (yBelow + estimatedHeight > visibleFrame.bottom) {
            y = Math.max(visibleFrame.top, yAbove);
            if (y < visibleFrame.top) {
                y = visibleFrame.top;
                estimatedHeight = Math.max(ViewDisplayUtils.dpToPx(context, 80), windowYTop - visibleFrame.top - ViewDisplayUtils.dpToPx(context, 8));
            }
        } else {
            y = yBelow;
            if (y + estimatedHeight > visibleFrame.bottom) {
                estimatedHeight = Math.max(ViewDisplayUtils.dpToPx(context, 80), visibleFrame.bottom - y - ViewDisplayUtils.dpToPx(context, 8));
            }
        }

        if (x + popupWidth > screenWidth) {
            x = screenWidth - popupWidth - ViewDisplayUtils.dpToPx(context, 8);
        }
        x = Math.max(0, x);

        lastPopupX = x;
        lastPopupY = y;
        popupWindow.setHeight(estimatedHeight);

        if (popupWindow.isShowing()) {
            popupWindow.update(x, y, popupWidth, estimatedHeight);
        } else {
            popupWindow.showAtLocation(editorView, Gravity.NO_GRAVITY, x, y);
        }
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
            ItemAutocompleteSuggestionBinding itemBinding = ItemAutocompleteSuggestionBinding.inflate(
                    android.view.LayoutInflater.from(context), parent, false);
            return new ViewHolder(itemBinding);
        }

        @SuppressLint("SetTextI18n")
        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            CompletionItem item = items.get(position);

            if (item.getType() == CompletionItem.Type.FILE || item.getType() == CompletionItem.Type.FOLDER) {
                holder.binding.tvTypeBadge.setVisibility(View.GONE);
                holder.binding.ivTypeIcon.setVisibility(View.VISIBLE);

                if (item.getType() == CompletionItem.Type.FOLDER) {
                    holder.binding.ivTypeIcon.setImageResource(R.drawable.ic_folder);
                    int folderColor = item.getCustomColor() != 0 ? item.getCustomColor() : colorPrimary;
                    holder.binding.ivTypeIcon.setColorFilter(folderColor, PorterDuff.Mode.SRC_IN);
                } else {
                    ViewIconHelper.setFileIconAndColor(holder.binding.ivTypeIcon, item.getLabel());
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
