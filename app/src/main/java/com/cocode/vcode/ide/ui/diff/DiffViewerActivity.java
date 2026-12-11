package com.cocode.vcode.ide.ui.diff;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.view.View;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.ViewModelProvider;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.databinding.ActivityDiffViewerBinding;
import com.cocode.vcode.ide.databinding.ItemDiffLineBinding;
import com.cocode.vcode.ide.git.model.GitFileItem;
import com.cocode.vcode.ide.ui.base.BaseActivity;
import com.cocode.vcode.ide.ui.editor.EditorActivity;
import com.cocode.vcode.ide.ui.util.FileIconHelper;
import com.cocode.vcode.ide.utils.FontManager;
import com.cocode.vcode.ide.ui.util.UiUtils;

import java.io.File;
import java.util.List;

/**
 * DiffViewerActivity provides a full-screen, responsive interface for reviewing Git diffs.
 * It supports word-level delta highlighting, hunk separation, and direct navigation to open
 * the viewed file in the code editor.
 */
public class DiffViewerActivity extends BaseActivity {

    public static final String EXTRA_PROJECT_PATH = "extra_project_path";
    public static final String EXTRA_FILE_PATH = "extra_file_path";
    public static final String EXTRA_FILE_NAME = "extra_file_name";
    public static final String EXTRA_IS_STAGED = "extra_is_staged";
    public static final String EXTRA_COMMIT_SHA = "extra_commit_sha";
    public static final String EXTRA_OLD_REF = "extra_old_ref";
    public static final String EXTRA_NEW_REF = "extra_new_ref";

    private ActivityDiffViewerBinding binding;
    private DiffViewerViewModel viewModel;

    private String projectPath;
    private String filePath;
    private String fileName;
    private boolean isStaged;
    private String commitSha;
    private String oldRef;
    private String newRef;

    /**
     * Factory method for creating an intent to inspect working-tree changes.
     */
    public static Intent newIntent(Context context, String projectPath, GitFileItem item) {
        Intent intent = new Intent(context, DiffViewerActivity.class);
        intent.putExtra(EXTRA_PROJECT_PATH, projectPath);
        intent.putExtra(EXTRA_FILE_PATH, item.getPath());
        intent.putExtra(EXTRA_FILE_NAME, item.getFileName());
        intent.putExtra(EXTRA_IS_STAGED, item.isStaged());
        return intent;
    }

    /**
     * Factory method for creating an intent to inspect a specific historical commit's changes.
     */
    public static Intent newIntent(Context context, String projectPath, String commitSha, GitFileItem item) {
        Intent intent = new Intent(context, DiffViewerActivity.class);
        intent.putExtra(EXTRA_PROJECT_PATH, projectPath);
        intent.putExtra(EXTRA_COMMIT_SHA, commitSha);
        intent.putExtra(EXTRA_FILE_PATH, item.getPath());
        intent.putExtra(EXTRA_FILE_NAME, item.getFileName());
        intent.putExtra(EXTRA_IS_STAGED, item.isStaged());
        return intent;
    }

    /**
     * Factory method for creating an intent to compare a file between two branch/tree references.
     */
    public static Intent newIntent(Context context, String projectPath, String oldRef, String newRef, GitFileItem item) {
        Intent intent = new Intent(context, DiffViewerActivity.class);
        intent.putExtra(EXTRA_PROJECT_PATH, projectPath);
        intent.putExtra(EXTRA_OLD_REF, oldRef);
        intent.putExtra(EXTRA_NEW_REF, newRef);
        intent.putExtra(EXTRA_FILE_PATH, item.getPath());
        intent.putExtra(EXTRA_FILE_NAME, item.getFileName());
        intent.putExtra(EXTRA_IS_STAGED, item.isStaged());
        return intent;
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        binding = ActivityDiffViewerBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        UiUtils.applySystemBarInsets(binding.getRoot());

        projectPath = getIntent().getStringExtra(EXTRA_PROJECT_PATH);
        filePath = getIntent().getStringExtra(EXTRA_FILE_PATH);
        fileName = getIntent().getStringExtra(EXTRA_FILE_NAME);
        isStaged = getIntent().getBooleanExtra(EXTRA_IS_STAGED, false);
        commitSha = getIntent().getStringExtra(EXTRA_COMMIT_SHA);
        oldRef = getIntent().getStringExtra(EXTRA_OLD_REF);
        newRef = getIntent().getStringExtra(EXTRA_NEW_REF);

        viewModel = new ViewModelProvider(this).get(DiffViewerViewModel.class);

        setupUI();
        setupObservers();

        if (savedInstanceState == null) {
            viewModel.loadDiff(projectPath, filePath, isStaged, commitSha, oldRef, newRef);
        }
    }

    private void setupUI() {
        FontManager fm = FontManager.getInstance();
        binding.tvDiffFilename.setTypeface(fm.getUiSemiBold(this));
        binding.tvDiffFilepath.setTypeface(fm.getUiFont(this));
        binding.btnGoToFile.setTypeface(fm.getUiSemiBold(this));
        binding.tvEmptyDiffTitle.setTypeface(fm.getUiSemiBold(this));

        String displayName = (fileName != null && !fileName.isEmpty()) ? fileName : filePath;
        binding.tvDiffFilename.setText(displayName);

        if (oldRef != null && newRef != null) {
            String shortOld = oldRef.replace("refs/heads/", "");
            String shortNew = newRef.replace("refs/remotes/", "");
            binding.tvDiffFilepath.setText(shortOld + " ➔ " + shortNew + " • " + (filePath != null ? filePath : ""));
        } else if (commitSha != null && !commitSha.trim().isEmpty()) {
            String shortSha = commitSha.length() > 7 ? commitSha.substring(0, 7) : commitSha;
            binding.tvDiffFilepath.setText(shortSha.concat(" • ").concat(filePath != null ? filePath : ""));
        } else {
            binding.tvDiffFilepath.setText(filePath != null ? filePath : "");
        }

        FileIconHelper.setFileIconAndColor(binding.ivFileIcon, displayName);

        binding.btnBack.setOnClickListener(v -> finish());

        setupGoToFileButton();
    }

    /**
     * Configures the "Go to file" editor button. If the file exists on disk, tapping
     * navigates straight to EditorActivity and closes the diff view.
     */
    private void setupGoToFileButton() {
        File fileToOpen = (projectPath != null && filePath != null) ? new File(projectPath, filePath) : null;
        if (fileToOpen != null && fileToOpen.exists()) {
            binding.btnGoToFile.setVisibility(View.VISIBLE);
            binding.btnGoToFile.setOnClickListener(v -> {
                Intent intent = new Intent(this, EditorActivity.class);
                intent.putExtra(EditorActivity.EXTRA_OPEN_FILE_PATH, fileToOpen.getAbsolutePath());
                intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                startActivity(intent);
                finish();
            });
        } else {
            binding.btnGoToFile.setVisibility(View.GONE);
        }
    }

    private static final int MAX_DISPLAY_LINE_CHARS = 4096;

    private void setupObservers() {
        viewModel.getIsLoading().observe(this, loading -> {
            binding.diffLoadingIndicator.setVisibility(Boolean.TRUE.equals(loading) ? View.VISIBLE : View.GONE);
        });

        viewModel.getErrorMessage().observe(this, error -> {
            if (error != null && !error.isEmpty()) {
                Toast.makeText(this, error, Toast.LENGTH_SHORT).show();
            }
        });

        viewModel.getDiffRenderData().observe(this, this::renderDiff);
    }

    /**
     * Renders precomputed unified diff lines and word-level highlight ranges without performing
     * expensive diff computation on the UI thread.
     */
    private void renderDiff(@Nullable DiffViewerViewModel.DiffRenderData renderData) {
        binding.layoutDiffLines.removeAllViews();

        if (renderData == null || renderData.isEmpty()) {
            binding.layoutEmptyState.setVisibility(View.VISIBLE);
            binding.diffScrollVertical.setVisibility(View.GONE);
            return;
        }

        binding.layoutEmptyState.setVisibility(View.GONE);
        binding.diffScrollVertical.setVisibility(View.VISIBLE);

        // Show diff statistics badge in the subtitle if present
        if (renderData.additions > 0 || renderData.deletions > 0) {
            String stats = "+" + renderData.additions + " -" + renderData.deletions;
            if (oldRef != null && newRef != null) {
                String shortOld = oldRef.replace("refs/heads/", "");
                String shortNew = newRef.replace("refs/remotes/", "");
                binding.tvDiffFilepath.setText(shortOld + " ➔ " + shortNew + " • " + stats + " • " + filePath);
            } else if (commitSha != null && !commitSha.trim().isEmpty()) {
                String shortSha = commitSha.length() > 7 ? commitSha.substring(0, 7) : commitSha;
                binding.tvDiffFilepath.setText(shortSha + " • " + stats + " • " + filePath);
            } else {
                binding.tvDiffFilepath.setText(stats + " • " + filePath);
            }
        }

        int addedBg = ContextCompat.getColor(this, com.cocode.vcode.ide.editor.ui.R.color.vcode_diff_added_bg);
        int addedText = ContextCompat.getColor(this, com.cocode.vcode.ide.editor.ui.R.color.vcode_diff_added_text);
        int addedWordBg = ContextCompat.getColor(this, com.cocode.vcode.ide.editor.ui.R.color.vcode_diff_added_word_bg);
        int removedBg = ContextCompat.getColor(this, com.cocode.vcode.ide.editor.ui.R.color.vcode_diff_removed_bg);
        int removedText = ContextCompat.getColor(this, com.cocode.vcode.ide.editor.ui.R.color.vcode_diff_removed_text);
        int removedWordBg = ContextCompat.getColor(this, com.cocode.vcode.ide.editor.ui.R.color.vcode_diff_removed_word_bg);
        int hunkBg = ContextCompat.getColor(this, com.cocode.vcode.ide.editor.ui.R.color.vcode_diff_hunk_bg);
        int hunkText = ContextCompat.getColor(this, com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_primary);
        int defaultText = ContextCompat.getColor(this, com.cocode.vcode.ide.editor.ui.R.color.vcode_text_secondary);

        for (DiffViewerViewModel.DiffLineItem item : renderData.lines) {
            ItemDiffLineBinding lineBinding = ItemDiffLineBinding.inflate(
                    getLayoutInflater(), binding.layoutDiffLines, false);

            switch (item.type) {
                case ADDED:
                    lineBinding.tvLineContent.setText(buildHighlightedLine(item, addedWordBg));
                    lineBinding.getRoot().setBackgroundColor(addedBg);
                    lineBinding.tvLineContent.setTextColor(addedText);
                    break;
                case REMOVED:
                    lineBinding.tvLineContent.setText(buildHighlightedLine(item, removedWordBg));
                    lineBinding.getRoot().setBackgroundColor(removedBg);
                    lineBinding.tvLineContent.setTextColor(removedText);
                    break;
                case HUNK_HEADER:
                    lineBinding.tvLineContent.setText(formatBoundedRawLine(item.rawLine));
                    lineBinding.getRoot().setBackgroundColor(hunkBg);
                    lineBinding.tvLineContent.setTextColor(hunkText);
                    break;
                default:
                    lineBinding.tvLineContent.setText(formatBoundedRawLine(item.rawLine));
                    lineBinding.tvLineContent.setTextColor(defaultText);
                    break;
            }

            binding.layoutDiffLines.addView(lineBinding.getRoot());
        }
    }

    @NonNull
    private CharSequence buildHighlightedLine(@NonNull DiffViewerViewModel.DiffLineItem item, int wordBgColor) {
        String rawLine = item.rawLine;
        List<DiffViewerViewModel.DiffRange> ranges = item.wordHighlights;
        if (ranges.isEmpty() && rawLine.length() <= MAX_DISPLAY_LINE_CHARS) {
            return rawLine;
        }

        String displayLine = formatBoundedRawLine(rawLine);
        if (ranges.isEmpty()) {
            return displayLine;
        }

        int bodyLimit = Math.min(rawLine.length(), MAX_DISPLAY_LINE_CHARS) - 1;
        SpannableStringBuilder ssb = new SpannableStringBuilder(displayLine);
        for (DiffViewerViewModel.DiffRange range : ranges) {
            // Range offsets are relative to the line body after the leading +/- sign.
            int start = Math.max(0, Math.min(range.start, bodyLimit)) + 1;
            int end = Math.max(start, Math.min(range.end, bodyLimit) + 1);
            if (end > start && end <= ssb.length()) {
                ssb.setSpan(new BackgroundColorSpan(wordBgColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return ssb;
    }

    @NonNull
    private String formatBoundedRawLine(@NonNull String rawLine) {
        if (rawLine.length() <= MAX_DISPLAY_LINE_CHARS) {
            return rawLine;
        }
        return rawLine.substring(0, MAX_DISPLAY_LINE_CHARS)
                + getString(R.string.vcode_diff_line_truncated, rawLine.length());
    }
}
