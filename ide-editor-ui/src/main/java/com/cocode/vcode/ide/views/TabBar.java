package com.cocode.vcode.ide.views;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.cocode.vcode.ide.editor.ui.R;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.editor.ui.databinding.ItemEditorTabBinding;
import com.cocode.vcode.ide.utils.FontManager;
import com.cocode.vcode.ide.views.util.ViewIconHelper;

import java.util.ArrayList;
import java.util.List;

/**
 * Horizontal tab bar displaying open editor files.
 * Manages tab switching, closing, unsaved change indicators, and middle-truncation of long file names.
 */
public class TabBar extends HorizontalScrollView {

    private LinearLayout tabContainer;
    private List<EditorFile> tabs = new ArrayList<>();
    private int activeIndex = -1;
    private OnTabClickListener tabClickListener;
    private OnTabCloseListener tabCloseListener;
    private boolean isAutoSaveOn = false;

    public TabBar(Context context) {
        super(context);
        init();
    }

    public TabBar(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        setHorizontalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setBackground(ContextCompat.getDrawable(getContext(), R.drawable.vcode_bg_toolbar));

        tabContainer = new LinearLayout(getContext());
        tabContainer.setOrientation(LinearLayout.HORIZONTAL);
        tabContainer.setLayoutParams(new LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));
        addView(tabContainer);
    }

    /**
     * Sets the list of open files and updates the active tab index.
     *
     * @param files     The list of open editor files.
     * @param activeIdx The index of the active file tab.
     */
    public void setTabs(List<EditorFile> files, int activeIdx) {
        List<EditorFile> newTabs = files != null ? new ArrayList<>(files) : new ArrayList<>();
        boolean sameTabs = this.tabs.size() == newTabs.size() && tabContainer.getChildCount() == newTabs.size();
        if (sameTabs) {
            for (int i = 0; i < newTabs.size(); i++) {
                EditorFile oldF = this.tabs.get(i);
                EditorFile newF = newTabs.get(i);
                if (oldF == null || newF == null || !java.util.Objects.equals(oldF.getId(), newF.getId())) {
                    sameTabs = false;
                    break;
                }
            }
        }

        this.tabs = newTabs;
        this.activeIndex = activeIdx;

        if (sameTabs) {
            for (int i = 0; i < tabContainer.getChildCount(); i++) {
                View child = tabContainer.getChildAt(i);
                ItemEditorTabBinding binding = (ItemEditorTabBinding) child.getTag();
                if (binding != null) {
                    EditorFile file = tabs.get(i);
                    String displayFileName = getFileName(file);
                    binding.tvFileName.setText(displayFileName);
                    updateTabActiveState(binding, i == activeIndex);
                    updateTabDirtyState(i, file.isDirty());
                }
            }
            scrollToActiveTab();
            return;
        }

        rebuildTabs();
        scrollToActiveTab();
    }

    /**
     * Updates the active tab selection and scrolls it into view.
     */
    public void setActiveTab(int index) {
        if (index == activeIndex) return;
        activeIndex = index;

        for (int i = 0; i < tabContainer.getChildCount(); i++) {
            View child = tabContainer.getChildAt(i);
            ItemEditorTabBinding binding = (ItemEditorTabBinding) child.getTag();
            if (binding != null) {
                updateTabActiveState(binding, i == activeIndex);
            }
        }
        scrollToActiveTab();
    }

    public void setAutoSaveOn(boolean autoSaveOn) {
        this.isAutoSaveOn = autoSaveOn;
        for (int i = 0; i < tabs.size(); i++) {
            updateTabDirtyState(i, tabs.get(i).isDirty());
        }
    }

    /**
     * Updates the unsaved changes dot indicator for the tab at the specified index.
     */
    public void updateTabDirtyState(int index, boolean dirty) {
        View tabView = tabContainer.getChildAt(index);
        if (tabView == null) return;

        ItemEditorTabBinding binding = (ItemEditorTabBinding) tabView.getTag();
        if (binding != null) {
            boolean showDot = dirty;
            if (tabs.get(index).getFileType() == FileType.API_TESTER || tabs.get(index).getFileType() == FileType.TERMINAL) showDot = false;
            else if (isAutoSaveOn) showDot = false;

            binding.dotDirty.setVisibility(showDot ? VISIBLE : GONE);
        }
    }

    public void addTab(EditorFile file) {
        tabs.add(file);
        View tabView = inflateTabView(tabs.size() - 1, file);
        tabContainer.addView(tabView);
    }

    public void removeTab(int index) {
        if (index < 0 || index >= tabs.size()) return;
        tabs.remove(index);
        tabContainer.removeViewAt(index);

        rebuildTabs();
    }

    public void setOnTabClickListener(OnTabClickListener l) {
        this.tabClickListener = l;
    }

    public void setOnTabCloseListener(OnTabCloseListener l) {
        this.tabCloseListener = l;
    }

    private void rebuildTabs() {
        tabContainer.removeAllViews();
        for (int i = 0; i < tabs.size(); i++) {
            tabContainer.addView(inflateTabView(i, tabs.get(i)));
        }
    }

    private View inflateTabView(int index, EditorFile file) {
        ItemEditorTabBinding binding = ItemEditorTabBinding.inflate(
                LayoutInflater.from(getContext()), tabContainer, false);

        FileType fileType = file.getFileType();
        if (fileType == null) fileType = FileType.TEXT;

        binding.ivFileIcon.setImageResource(ViewIconHelper.getIconResId(fileType));
        binding.ivFileIcon.setImageTintList(android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(getContext(), ViewIconHelper.getColorResId(fileType))));

        String displayFileName = getFileName(file);
        binding.tvFileName.setText(displayFileName);
        binding.tvFileName.setTypeface(FontManager.getInstance().getUiMedium(getContext()));

        boolean showDot = file.isDirty();
        if (file.getFileType() == FileType.API_TESTER || file.getFileType() == FileType.TERMINAL) showDot = false;
        else if (isAutoSaveOn) showDot = false;

        binding.dotDirty.setVisibility(showDot ? VISIBLE : GONE);

        updateTabActiveState(binding, index == activeIndex);

        binding.getRoot().setOnClickListener(v -> {
            if (tabClickListener != null) {
                int currentIndex = tabContainer.indexOfChild(binding.getRoot());
                if (currentIndex >= 0) tabClickListener.onTabClick(currentIndex);
            }
        });

        binding.btnClose.setOnClickListener(v -> {
            if (tabCloseListener != null) {
                int currentIndex = tabContainer.indexOfChild(binding.getRoot());
                if (currentIndex >= 0) tabCloseListener.onTabClose(currentIndex);
            }
        });

        binding.getRoot().setTag(binding);
        return binding.getRoot();
    }

    /**
     * Truncates long file names with an ellipsis in the middle while preserving the file extension.
     */
    @Nullable
    private String getFileName(EditorFile file) {
        if (file.getFileType() == FileType.API_TESTER) {
            return "API Tester";
        }
        if (file.getFileType() == FileType.TERMINAL) {
            String name = file.getFileName();
            if ("Terminal".equals(name)) {
                int terminalCount = 0;
                for (EditorFile ef : tabs) {
                    if (ef != null && ef.getFileType() == FileType.TERMINAL) terminalCount++;
                }
                if (terminalCount > 1) {
                    return "Terminal 1";
                }
            }
            return name;
        }
        String displayFileName = file.getFileName();
        if (displayFileName != null && displayFileName.length() > 12) {
            int dotIndex = displayFileName.lastIndexOf('.');
            if (dotIndex > 0) {
                String extension = displayFileName.substring(dotIndex);
                int prefixLength = 12 - 3 - extension.length();

                if (prefixLength > 0) {
                    displayFileName = displayFileName.substring(0, prefixLength) + "..." + extension;
                } else {
                    displayFileName = displayFileName.substring(0, 3) + "..." + extension;
                }
            } else {
                displayFileName = displayFileName.substring(0, 9) + "...";
            }
        }
        return displayFileName;
    }

    private void updateTabActiveState(ItemEditorTabBinding binding, boolean active) {
        binding.getRoot().setSelected(active);

        int bgDrawable = active
                ? R.drawable.vcode_bg_editor_tab_active
                : R.drawable.vcode_bg_editor_tab_inactive;
        binding.getRoot().setBackground(ContextCompat.getDrawable(getContext(), bgDrawable));

        int textColor = active
                ? ContextCompat.getColor(getContext(), R.color.vcode_text_primary)
                : ContextCompat.getColor(getContext(), R.color.vcode_text_secondary);
        binding.tvFileName.setTextColor(textColor);
    }

    /**
     * Smoothly scrolls the tab bar to center the active tab in the viewport.
     */
    private void scrollToActiveTab() {
        if (activeIndex < 0 || activeIndex >= tabContainer.getChildCount()) return;

        View tabView = tabContainer.getChildAt(activeIndex);
        if (tabView != null) {
            post(() -> {
                int scrollX = tabView.getLeft() - (getWidth() / 2) + (tabView.getWidth() / 2);
                smoothScrollTo(Math.max(0, scrollX), 0);
            });
        }
    }

    public interface OnTabClickListener {
        void onTabClick(int index);
    }

    public interface OnTabCloseListener {
        void onTabClose(int index);
    }
}